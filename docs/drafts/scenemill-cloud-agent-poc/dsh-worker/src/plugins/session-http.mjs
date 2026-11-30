import {
  SessionPersistence,
  SessionPersistenceRevision,
  SessionAlreadyExistsError,
  SessionAlreadyOwnedError,
  SessionHandleClosedError,
  SessionOwnershipLostError,
  SessionPersistenceNotFoundError,
  SessionReadOnlyError,
  assertContiguous,
  materializeAppendBatch,
  materializeCreateHeader,
  validateStoredEvents,
} from '@deepseek-ai/dsh-session-persistence'
import { SessionLogOffset } from '@deepseek-ai/dsh-session'

const LIVE_WRITE_BATCH_DELAY_MS = 150

class HttpSessionHandle {
  #chain = Promise.resolve()
  #closing
  #buffered = []
  #batchTimer
  #drainPaused = false
  #draining
  #cursor
  #materialized
  #generation
  #tenantId

  constructor(storage, id, header, access, state) {
    this.storage = storage
    this.id = id
    this.header = header
    this.access = access
    this.inheritedEventCount = SessionLogOffset(state.inheritedEventCount ?? 0)
    this.#cursor = state.cursor ?? 0
    this.#materialized = Boolean(state.materialized)
    this.#generation = state.generation ?? 1
    this.#tenantId = state.tenantId
  }

  get generation() {
    return this.#generation
  }

  async read(offset = 0, length = Number.MAX_SAFE_INTEGER, options) {
    this.#assertOpen('read')
    options?.signal?.throwIfAborted()
    if (!this.#materialized && this.access === 'write') {
      return { eventState: 'detached', events: [] }
    }
    const events = await this.storage.fetchEvents(this.id, this.#tenantId, offset, length, options?.signal)
    validateStoredEvents(this.header, events)
    return { eventState: 'detached', events }
  }

  async append(events, options) {
    this.#assertOpen('append')
    const batch = materializeAppendBatch(events)
    return this.#run('append', async () => {
      options?.signal?.throwIfAborted()
      await this.#persistContiguous(batch)
    })
  }

  flush(options) {
    return this.#run('flush', async () => {
      options?.signal?.throwIfAborted()
      if (this.access !== 'write') throw new SessionReadOnlyError(this.id, 'flush')
      if (!this.#materialized) {
        await this.storage.materializeHeader({
          id: this.id,
          tenantId: this.#tenantId,
          generation: this.#generation,
        })
        this.#materialized = true
      }
    })
  }

  close() {
    return (this.#closing ??= (async () => {
      let drainFailure
      for (;;) {
        try {
          await this.drainLive()
        } catch (err) {
          drainFailure = err
          break
        }
        await this.#chain
        if (this.#buffered.length === 0) break
      }
      await this.#chain
      let releaseFailure
      if (this.access === 'write') {
        try {
          await this.storage.releaseLease(this.id, this.#tenantId, this.#generation)
        } catch (err) {
          releaseFailure = err
        }
      }
      this.storage.releaseHandle(this)
      if (drainFailure && releaseFailure) {
        throw new AggregateError([drainFailure, releaseFailure], `session "${this.id}": close failed`)
      }
      if (drainFailure) throw drainFailure
      if (releaseFailure) throw releaseFailure
    })())
  }

  [Symbol.asyncDispose]() {
    return this.close()
  }

  enqueueLive(event, onError) {
    this.#buffered.push(structuredClone(event))
    if (this.#batchTimer !== undefined || this.#drainPaused) return
    this.#batchTimer = setTimeout(() => {
      this.#batchTimer = undefined
      this.drainLive().catch(onError)
    }, LIVE_WRITE_BATCH_DELAY_MS)
  }

  drainLive() {
    return (this.#draining ??= this.#drainBuffered().finally(() => {
      this.#draining = undefined
    }))
  }

  async #drainBuffered() {
    if (this.#batchTimer !== undefined) {
      clearTimeout(this.#batchTimer)
      this.#batchTimer = undefined
    }
    this.#drainPaused = false
    while (this.#buffered.length > 0) {
      await this.#enqueueChain(async () => {
        const batch = this.#buffered.splice(0)
        try {
          await this.#persistContiguous(materializeAppendBatch(batch))
        } catch (err) {
          this.#buffered = batch.concat(this.#buffered)
          this.#drainPaused = true
          throw err
        }
      })
    }
  }

  async #persistContiguous(batch) {
    if (this.access !== 'write') throw new SessionReadOnlyError(this.id, 'append')
    if (batch.length === 0) return
    assertContiguous(this.id, batch, this.#cursor)
    await this.storage.appendEvents({
      id: this.id,
      tenantId: this.#tenantId,
      generation: this.#generation,
      events: batch,
    })
    this.#materialized = true
    this.#cursor += batch.length
  }

  #enqueueChain(op) {
    const next = this.#chain.then(op)
    this.#chain = next.catch(() => {})
    return next
  }

  #run(operation, op) {
    this.#assertOpen(operation)
    return this.#enqueueChain(async () => {
      this.#assertOpen(operation)
      return op()
    })
  }

  #assertOpen(operation) {
    if (this.#closing !== undefined) throw new SessionHandleClosedError(this.id, operation)
  }
}

export class HttpSessionPersistence extends SessionPersistence {
  #writers = new Map()
  #openHandles = new Set()
  #sessionScopes = new Map()

  constructor(ctx, config) {
    super(ctx)
    this.baseUrl = config.baseUrl.replace(/\/+$/, '')
    this.workerAuthKey = config.internalSecret
    this.workerId = config.workerId
    this.fetchImpl = config.fetchImpl ?? globalThis.fetch
  }

  bindTurnScope(sessionId, scope) {
    this.#sessionScopes.set(sessionId, scope)
  }

  clearTurnScope(sessionId) {
    this.#sessionScopes.delete(sessionId)
  }

  #scopeFor(sessionId) {
    return this.#sessionScopes.get(sessionId) ?? {
      tenantId: 'default-tenant',
      projectId: 'default-project',
      ownerUserId: 'system',
      preset: 'script_copilot',
    }
  }

  async create(header, options) {
    options?.signal?.throwIfAborted()
    const snapshot = materializeCreateHeader(header)
    if (this.#writers.has(snapshot.id)) {
      throw new SessionAlreadyExistsError(snapshot.id)
    }
    const scope = this.#scopeFor(snapshot.id)
    const res = await this.#request('POST', '/sessions', scope.tenantId, {
      sessionId: snapshot.id,
      projectId: scope.projectId,
      ownerUserId: scope.ownerUserId,
      preset: scope.preset,
      header: snapshot,
      inheritedEventCount: options?.inheritedEventCount ?? 0,
      workerId: this.workerId,
      expectedGeneration: scope.ownerGeneration,
    }, options?.signal)

    if (res.status === 409) throw new SessionAlreadyExistsError(snapshot.id)
    if (!res.ok) throw new Error(`persistence create failed (${res.status}): ${await res.text()}`)
    const data = await res.json()

    const handle = new HttpSessionHandle(this, snapshot.id, snapshot, 'write', {
      cursor: 0,
      materialized: true,
      inheritedEventCount: options?.inheritedEventCount ?? 0,
      generation: data.generation,
      tenantId: scope.tenantId,
    })
    this.#adopt(handle)
    return handle
  }

  async open(id, access, options) {
    options?.signal?.throwIfAborted()
    if (access === 'write' && this.#writers.has(id)) {
      throw new SessionAlreadyOwnedError(id)
    }
    const scope = this.#scopeFor(id)
    const res = await this.#request('POST', `/sessions/${encodeURIComponent(id)}/open`, scope.tenantId, {
      access,
      workerId: this.workerId,
      expectedGeneration: scope.ownerGeneration,
    }, options?.signal)

    if (res.status === 404) throw new SessionPersistenceNotFoundError(id)
    if (res.status === 409) throw new SessionAlreadyOwnedError(id)
    if (!res.ok) throw new Error(`persistence open failed (${res.status}): ${await res.text()}`)
    const data = await res.json()

    const handle = new HttpSessionHandle(this, id, data.header, access, {
      cursor: (data.lastSeq ?? -1) + 1,
      materialized: true,
      inheritedEventCount: data.inheritedEventCount ?? 0,
      generation: data.generation,
      tenantId: scope.tenantId,
    })
    this.#adopt(handle)
    return handle
  }

  async flush() {
    const errors = []
    for (const writer of [...this.#writers.values()]) {
      try {
        await writer.drainLive()
        await writer.flush()
      } catch (err) {
        if (err instanceof SessionHandleClosedError) continue
        errors.push(err)
      }
    }
    if (errors.length > 0) throw new AggregateError(errors, 'session-persistence-http flush failed')
  }

  async stat(id, options) {
    options?.signal?.throwIfAborted()
    const scope = this.#scopeFor(id)
    const res = await this.#request('GET', `/sessions/${encodeURIComponent(id)}`, scope.tenantId, undefined, options?.signal)
    if (res.status === 404) return undefined
    if (!res.ok) throw new Error(`persistence stat failed (${res.status}): ${await res.text()}`)
    const data = await res.json()
    return {
      header: data.header,
      formatStatus: 'current',
      revision: SessionPersistenceRevision(String(data.revision ?? 0)),
      eventCount: (data.lastSeq ?? -1) + 1,
    }
  }

  async list(options) {
    options?.signal?.throwIfAborted()
    const res = await this.#request('GET', '/sessions', 'default-tenant', undefined, options?.signal)
    if (!res.ok) throw new Error(`persistence list failed (${res.status}): ${await res.text()}`)
    const items = await res.json()
    return items.map((item) => ({
      header: item.header,
      formatStatus: 'current',
      revision: SessionPersistenceRevision(String(item.revision ?? 0)),
      eventCount: (item.lastSeq ?? -1) + 1,
    }))
  }

  async fetchEvents(id, tenantId, offset, length, signal) {
    const qs = `?offset=${encodeURIComponent(offset)}&limit=${encodeURIComponent(Math.min(length, 10000))}`
    const res = await this.#request('GET', `/sessions/${encodeURIComponent(id)}/events${qs}`, tenantId, undefined, signal)
    if (res.status === 404) throw new SessionPersistenceNotFoundError(id)
    if (!res.ok) throw new Error(`persistence read failed (${res.status}): ${await res.text()}`)
    const data = await res.json()
    return data.events ?? []
  }

  async materializeHeader(payload) {
    const res = await this.#request('POST', `/sessions/${encodeURIComponent(payload.id)}/flush`, payload.tenantId, {
      workerId: this.workerId,
      generation: payload.generation,
    })
    if (res.status === 409 || res.status === 412) {
      throw new SessionOwnershipLostError(payload.id, `fencing rejected at generation ${payload.generation}`)
    }
    if (!res.ok) throw new Error(`persistence flush failed (${res.status}): ${await res.text()}`)
  }

  async appendEvents(payload) {
    const res = await this.#request('POST', `/sessions/${encodeURIComponent(payload.id)}/events`, payload.tenantId, {
      workerId: this.workerId,
      generation: payload.generation,
      events: payload.events,
    })
    if (res.status === 409 || res.status === 412) {
      throw new SessionOwnershipLostError(payload.id, `fencing rejected at generation ${payload.generation}`)
    }
    if (!res.ok) throw new Error(`persistence append failed (${res.status}): ${await res.text()}`)
  }

  async releaseLease(id, tenantId, generation) {
    const res = await this.#request('POST', `/sessions/${encodeURIComponent(id)}/release`, tenantId, {
      workerId: this.workerId,
      generation,
    })
    if (!res.ok && res.status !== 404 && res.status !== 409) {
      throw new Error(`persistence release failed (${res.status}): ${await res.text()}`)
    }
  }

  #adopt(handle) {
    this.#openHandles.add(handle)
    if (handle.access === 'write') this.#writers.set(handle.id, handle)
  }

  releaseHandle(handle) {
    this.#openHandles.delete(handle)
    if (handle.access === 'write' && this.#writers.get(handle.id) === handle) {
      this.#writers.delete(handle.id)
    }
  }

  installLiveRouting(ctx) {
    return ctx.effect(() => {
      const offEvent = ctx.on('session/event', (session, event) => {
        this.#writers.get(session.id)?.enqueueLive(event, (err) => {
          ctx.logger.warn(`session-http: background write failed for ${session.id}: ${String(err)}`)
        })
      })
      const offFlush = ctx.on('session/flush', (session) => {
        const writer = this.#writers.get(session.id)
        if (!writer) return undefined
        return (async () => {
          await writer.drainLive()
          await writer.flush()
        })()
      })
      const offDisposed = ctx.on('session/disposed', (session) => {
        const writer = this.#writers.get(session.id)
        if (!writer) return
        writer.close().catch((err) => {
          ctx.logger.warn(`session-http: close drain failed for ${session.id}: ${String(err)}`)
        })
      })
      return async () => {
        offEvent()
        offFlush()
        offDisposed()
        for (const handle of [...this.#openHandles]) {
          await handle.close().catch(() => {})
        }
      }
    }, 'scenemill-session-http live routing')
  }

  async #request(method, path, tenantId, body, signal) {
    return this.fetchImpl(`${this.baseUrl}${path}`, {
      method,
      headers: {
        'Content-Type': 'application/json',
        'X-Internal-Worker-Secret': this.workerAuthKey,
        'X-Tenant-Id': tenantId,
        'X-Worker-Id': this.workerId,
      },
      body: body === undefined ? undefined : JSON.stringify(body),
      signal,
    })
  }
}

export const name = 'scenemill-session-http'

export function apply(ctx, config = {}) {
  const service = new HttpSessionPersistence(ctx, {
    baseUrl: config.baseUrl || process.env.PERSISTENCE_BASE_URL || 'http://localhost:18080/internal/v1/persistence',
    internalSecret: config.internalSecret || process.env.WORKER_INTERNAL_SECRET || '',
    workerId: config.workerId || process.env.WORKER_ID || 'dsh-worker-1',
    fetchImpl: config.fetchImpl,
  })
  service.installLiveRouting(ctx)
  return service
}

package org.dddml.scenemill.agentpoc.mcp;

import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * Stateless Streamable HTTP MCP Server (`/mcp`) mirroring SceneMill's production MCP Server.
 *
 * Every request is authenticated independently via the short-lived per-turn delegated JWT:
 * - Only tools belonging to `claims.allowedDomains()` are returned in `tools/list`
 * - Every `tools/call` enforces `claims.projectId()` containment (403/JSON-RPC error on mismatch)
 */
@RestController
@RequestMapping("/mcp")
public class StatelessMcpController {

    private final DelegatedTokenService tokenService;

    public StatelessMcpController(DelegatedTokenService tokenService) {
        this.tokenService = tokenService;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> handleRpc(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> rpcRequest
    ) {
        Object id = rpcRequest.get("id");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(rpcError(id, -32001, "Missing or invalid delegated Bearer token"));
        }

        DelegatedTokenService.DelegatedClaims claims;
        try {
            claims = tokenService.verify(authHeader.substring("Bearer ".length()).trim());
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(rpcError(id, -32001, "Delegated token rejected: " + ex.getMessage()));
        }

        String method = String.valueOf(rpcRequest.getOrDefault("method", ""));
        if ("tools/list".equals(method)) {
            return ResponseEntity.ok(Map.of(
                    "jsonrpc", "2.0",
                    "id", id,
                    "result", Map.of("tools", listPermittedTools(claims.allowedDomains()))
            ));
        }

        if ("tools/call".equals(method)) {
            @SuppressWarnings("unchecked")
            Map<String, Object> params = (Map<String, Object>) rpcRequest.getOrDefault("params", Map.of());
            String toolName = String.valueOf(params.getOrDefault("name", ""));
            @SuppressWarnings("unchecked")
            Map<String, Object> args = (Map<String, Object>) params.getOrDefault("arguments", Map.of());
            return ResponseEntity.ok(dispatchTool(id, toolName, args, claims));
        }

        return ResponseEntity.ok(rpcError(id, -32601, "Method not found: " + method));
    }

    private List<Map<String, Object>> listPermittedTools(Set<String> allowedDomains) {
        List<Map<String, Object>> tools = new ArrayList<>();
        if (allowedDomains.contains("character")) {
            tools.add(Map.of(
                    "name", "character_list",
                    "description", "List characters and reference image status for the authorized SceneMill project",
                    "inputSchema", Map.of(
                            "type", "object",
                            "properties", Map.of("projectId", Map.of("type", "string"))
                    ),
                    "annotations", Map.of("readOnlyHint", true)
            ));
        }
        if (allowedDomains.contains("script")) {
            tools.add(Map.of(
                    "name", "script_scene_summary",
                    "description", "Summarize episodes and dialogue style for the authorized SceneMill project",
                    "inputSchema", Map.of(
                            "type", "object",
                            "properties", Map.of("episodeNumber", Map.of("type", "integer"))
                    ),
                    "annotations", Map.of("readOnlyHint", true)
            ));
        }
        if (allowedDomains.contains("storyboard")) {
            tools.add(Map.of(
                    "name", "storyboard_panel_list",
                    "description", "List storyboard panels, dialoguePromptMode, and frame dependencies",
                    "inputSchema", Map.of(
                            "type", "object",
                            "properties", Map.of("sceneId", Map.of("type", "string"))
                    ),
                    "annotations", Map.of("readOnlyHint", true)
            ));
        }
        return tools;
    }

    private Map<String, Object> dispatchTool(
            Object id,
            String toolName,
            Map<String, Object> args,
            DelegatedTokenService.DelegatedClaims claims
    ) {
        // Enforce project scope containment: model arguments can never escape the delegated projectId
        Object requestedProject = args.get("projectId");
        if (requestedProject != null && !claims.projectId().equals(requestedProject.toString())) {
            return rpcError(id, -32003, "Project scope violation: not authorized for project " + requestedProject);
        }

        return switch (toolName) {
            case "character_list" -> {
                if (!claims.allowedDomains().contains("character")) {
                    yield rpcError(id, -32003, "Domain 'character' not granted in delegated token");
                }
                yield Map.of(
                        "jsonrpc", "2.0",
                        "id", id,
                        "result", Map.of(
                                "tenantId", claims.tenantId(),
                                "projectId", claims.projectId(),
                                "characters", List.of(
                                        Map.of("id", "char-01", "name", "林小婉", "hasReferenceImage", true),
                                        Map.of("id", "char-02", "name", "陈默", "hasReferenceImage", false)
                                )
                        )
                );
            }
            case "script_scene_summary" -> {
                if (!claims.allowedDomains().contains("script")) {
                    yield rpcError(id, -32003, "Domain 'script' not granted in delegated token");
                }
                yield Map.of(
                        "jsonrpc", "2.0",
                        "id", id,
                        "result", Map.of(
                                "projectId", claims.projectId(),
                                "dialoguePromptMode", "DIALOGUE_IN_PROMPT",
                                "scenes", List.of(
                                        Map.of("sceneId", "scene-ep03-01", "title", "咖啡馆对峙", "panels", 6)
                                )
                        )
                );
            }
            case "storyboard_panel_list" -> {
                if (!claims.allowedDomains().contains("storyboard")) {
                    yield rpcError(id, -32003, "Domain 'storyboard' not granted in delegated token");
                }
                yield Map.of(
                        "jsonrpc", "2.0",
                        "id", id,
                        "result", Map.of(
                                "projectId", claims.projectId(),
                                "panels", List.of(
                                        Map.of("panelId", "panel-ep03-s01", "durationSeconds", 5, "dialoguePromptMode", "DIALOGUE_IN_PROMPT")
                                )
                        )
                );
            }
            default -> rpcError(id, -32601, "Unknown tool: " + toolName);
        };
    }

    private Map<String, Object> rpcError(Object id, int code, String message) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("jsonrpc", "2.0");
        err.put("id", id);
        err.put("error", Map.of("code", code, "message", message));
        return err;
    }
}

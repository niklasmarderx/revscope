package dev.niklasmarder.revscope.web;

import dev.niklasmarder.revscope.model.DecompiledFunction;
import dev.niklasmarder.revscope.service.AnalysisStore;
import dev.niklasmarder.revscope.service.AiService;
import tools.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Implements the MCP Streamable HTTP transport on POST /mcp.
 *
 * No external MCP SDK is needed — the protocol is plain JSON-RPC 2.0 with
 * single-message SSE responses. The five tools exposed are:
 *   list_analyses, get_analysis, list_functions, decompile_function, explain_function
 */
@RestController
@RequestMapping("/mcp")
@CrossOrigin(origins = "*", allowedHeaders = "*", methods = {RequestMethod.POST, RequestMethod.OPTIONS})
public class McpController {

    private static final String PROTOCOL_VERSION = "2024-11-05";
    private static final String SERVER_NAME = "revscope";
    private static final String SERVER_VERSION = "1.0.0";

    private final AnalysisStore store;
    private final AiService ai;
    private final ObjectMapper mapper;

    public McpController(AnalysisStore store, AiService ai, ObjectMapper mapper) {
        this.store = store;
        this.ai = ai;
        this.mapper = mapper;
    }

    @PostMapping(
        consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = {MediaType.TEXT_EVENT_STREAM_VALUE, MediaType.APPLICATION_JSON_VALUE}
    )
    public ResponseEntity<StreamingResponseBody> handle(
        @RequestBody String rawBody
    ) throws Exception {
        Map<String, Object> req = mapper.readValue(rawBody, Map.class);
        String method = (String) req.get("method");
        Object id = req.get("id");

        // Notifications (no id) — just acknowledge
        if (id == null) {
            return ResponseEntity.ok().build();
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> params = req.containsKey("params")
            ? (Map<String, Object>) req.get("params")
            : Map.of();

        Map<String, Object> result;
        try {
            result = dispatch(method, params);
        } catch (Exception e) {
            result = null; // handled below as error
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("jsonrpc", "2.0");
            err.put("id", id);
            err.put("error", Map.of("code", -32603, "message", e.getMessage()));
            return sseResponse(err);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("result", result);
        return sseResponse(response);
    }

    // ── Dispatch ──────────────────────────────────────────────────────────────

    private Map<String, Object> dispatch(String method, Map<String, Object> params) {
        return switch (method) {
            case "initialize"    -> initialize();
            case "tools/list"    -> toolsList();
            case "tools/call"    -> toolsCall(params);
            default              -> throw new IllegalArgumentException("Unknown method: " + method);
        };
    }

    // ── MCP Lifecycle ─────────────────────────────────────────────────────────

    private Map<String, Object> initialize() {
        return Map.of(
            "protocolVersion", PROTOCOL_VERSION,
            "capabilities", Map.of("tools", Map.of()),
            "serverInfo", Map.of("name", SERVER_NAME, "version", SERVER_VERSION)
        );
    }

    // ── Tool Registry ─────────────────────────────────────────────────────────

    private Map<String, Object> toolsList() {
        List<Map<String, Object>> tools = List.of(
            tool("list_analyses",
                "List all binary analyses stored in revscope.",
                schema()),
            tool("get_analysis",
                "Get the full detail of one analysis (functions, strings, imports).",
                schema("id", "string", "Analysis ID returned by list_analyses")),
            tool("list_functions",
                "List all functions discovered in a binary analysis.",
                schema("id", "string", "Analysis ID")),
            tool("decompile_function",
                "Get the decompiled C-like source for one function.",
                schema("id", "string", "Analysis ID", "address", "string", "Function address (hex)")),
            tool("explain_function",
                "Get an AI-generated name suggestion and summary for one decompiled function.",
                schema("id", "string", "Analysis ID", "address", "string", "Function address (hex)"))
        );
        return Map.of("tools", tools);
    }

    // ── Tool Implementations ──────────────────────────────────────────────────

    private Map<String, Object> toolsCall(Map<String, Object> params) {
        String name = (String) params.get("name");
        @SuppressWarnings("unchecked")
        Map<String, Object> args = params.containsKey("arguments")
            ? (Map<String, Object>) params.get("arguments")
            : Map.of();

        String text = switch (name) {
            case "list_analyses"      -> callListAnalyses();
            case "get_analysis"       -> callGetAnalysis(args);
            case "list_functions"     -> callListFunctions(args);
            case "decompile_function" -> callDecompileFunction(args);
            case "explain_function"   -> callExplainFunction(args);
            default                   -> throw new IllegalArgumentException("Unknown tool: " + name);
        };

        return Map.of("content", List.of(Map.of("type", "text", "text", text)));
    }

    private String callListAnalyses() {
        var list = store.all();
        if (list.isEmpty()) return "No analyses found.";
        var sb = new StringBuilder();
        for (var a : list) {
            sb.append("ID: ").append(a.id())
              .append("  File: ").append(a.fileName())
              .append("  Arch: ").append(a.arch())
              .append("  Functions: ").append(a.functionCount())
              .append("  Status: ").append(a.status())
              .append('\n');
        }
        return sb.toString().trim();
    }

    private String callGetAnalysis(Map<String, Object> args) {
        String id = required(args, "id");
        var detail = store.detail(id)
            .orElseThrow(() -> new IllegalArgumentException("Analysis not found: " + id));
        var sb = new StringBuilder();
        sb.append("File: ").append(detail.summary().fileName())
          .append("\nArch: ").append(detail.summary().arch())
          .append("\nFunctions: ").append(detail.summary().functionCount())
          .append("\nStrings: ").append(detail.strings().size())
          .append("\nImports: ").append(detail.imports().size())
          .append("\n\nFunctions:\n");
        for (var fn : detail.functions()) {
            sb.append("  ").append(fn.address()).append("  ").append(fn.name())
              .append("  (").append(fn.size()).append(" bytes)\n");
        }
        if (!detail.imports().isEmpty()) {
            sb.append("\nImports:\n");
            for (var imp : detail.imports()) {
                sb.append("  ").append(imp.name()).append(" from ").append(imp.library()).append('\n');
            }
        }
        return sb.toString().trim();
    }

    private String callListFunctions(Map<String, Object> args) {
        String id = required(args, "id");
        var detail = store.detail(id)
            .orElseThrow(() -> new IllegalArgumentException("Analysis not found: " + id));
        if (detail.functions().isEmpty()) return "No functions found.";
        var sb = new StringBuilder();
        for (var fn : detail.functions()) {
            sb.append(fn.address()).append("  ").append(fn.name())
              .append("  size=").append(fn.size())
              .append("  params=").append(fn.paramCount()).append('\n');
        }
        return sb.toString().trim();
    }

    private String callDecompileFunction(Map<String, Object> args) {
        String id = required(args, "id");
        String address = required(args, "address");
        var fn = store.function(id, address)
            .orElseThrow(() -> new IllegalArgumentException(
                "Function not found: analysis=" + id + " address=" + address));
        return fn.signature() + "\n\n" + fn.code();
    }

    private String callExplainFunction(Map<String, Object> args) {
        String id = required(args, "id");
        String address = required(args, "address");
        DecompiledFunction fn = store.function(id, address)
            .orElseThrow(() -> new IllegalArgumentException(
                "Function not found: analysis=" + id + " address=" + address));
        var explanation = ai.explain(fn);
        return "Suggested name: " + explanation.suggestedName() +
               "\nSummary: " + explanation.summary() +
               "\nSource: " + explanation.source();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static String required(Map<String, Object> args, String key) {
        Object v = args.get(key);
        if (v == null) throw new IllegalArgumentException("Missing argument: " + key);
        return v.toString();
    }

    private static Map<String, Object> tool(String name, String description, Map<String, Object> inputSchema) {
        return Map.of("name", name, "description", description, "inputSchema", inputSchema);
    }

    private static Map<String, Object> schema(String... pairs) {
        Map<String, Object> props = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        for (int i = 0; i < pairs.length - 1; i += 3) {
            props.put(pairs[i], Map.of("type", pairs[i + 1], "description", pairs[i + 2]));
            required.add(pairs[i]);
        }
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("type", "object");
        if (!props.isEmpty()) s.put("properties", props);
        if (!required.isEmpty()) s.put("required", required);
        return s;
    }

    private ResponseEntity<StreamingResponseBody> sseResponse(Map<String, Object> body) throws Exception {
        String json = mapper.writeValueAsString(body);
        byte[] payload = ("event: message\ndata: " + json + "\n\n").getBytes(StandardCharsets.UTF_8);
        StreamingResponseBody stream = out -> { out.write(payload); out.flush(); };
        return ResponseEntity.ok()
            .contentType(MediaType.TEXT_EVENT_STREAM)
            .body(stream);
    }
}

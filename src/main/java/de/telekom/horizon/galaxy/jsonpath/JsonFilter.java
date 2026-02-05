package de.telekom.horizon.galaxy.jsonpath;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;
import com.jayway.jsonpath.spi.json.JacksonJsonProvider;
import com.jayway.jsonpath.spi.mapper.JacksonMappingProvider;
import de.telekom.horizon.galaxy.filters.JsonPathJacksonJsonProvider;
import lombok.Getter;

import java.util.ArrayList;
import java.util.List;

public class JsonFilter {

    @Getter
    private final List<String> paths;

    private final DocumentContext objectContext;

    private final List<String> normalizedFilters;

    private static final ObjectMapper objectMapper = new ObjectMapper();

    public JsonFilter(List<String> paths, DocumentContext objectContext, List<String> normalizedFilters) {
        this.paths = new ArrayList<>();
        if (paths != null) {
            this.paths.addAll(paths);
        }
        this.objectContext = objectContext;
        this.normalizedFilters = normalizedFilters != null ? new ArrayList<>(normalizedFilters) : List.of();
    }

    /**
     * Creates a JsonIndex by applying a list of JSONPath filters to the provided ObjectNode.
     * Filters are prefixed with "$." if they do not already start with a "$".
     * Matching paths are extracted and included in the JsonIndex.
     *
     * @param node the ObjectNode to be processed and filtered
     * @param filters the list of JSONPath filter expressions to apply to the input ObjectNode
     * @return a JsonIndex containing the filtered and indexed JSON paths
     */
    public static JsonFilter of(ObjectNode node, List<String> filters) {
        // Context used to read actual values later (do NOT use AS_PATH_LIST here)
        var data = JsonPath.using(
                Configuration.builder()
                        .jsonProvider(new JsonPathJacksonJsonProvider())
                        .mappingProvider(new JacksonMappingProvider())
                        .options(Option.DEFAULT_PATH_LEAF_TO_NULL, Option.SUPPRESS_EXCEPTIONS)
                        .build()
        ).parse(node);

        var structureParseCtx = Configuration.builder()
                .jsonProvider(new JacksonJsonProvider())
                .mappingProvider(new JacksonMappingProvider())
                .options(Option.AS_PATH_LIST, Option.SUPPRESS_EXCEPTIONS)
                .build();

        var indexedPaths = new ArrayList<String>();
        for (var filter : filters) {
            var prefixedFilter = filter.startsWith("$") ? filter : "$." + filter;
            var normalized = normalizeFilter(prefixedFilter);

            Object structureObj = structureParseCtx.jsonProvider().parse(data.jsonString());
            Object result = JsonPath.using(structureParseCtx).parse(structureObj).read(normalized);
            if (result instanceof List<?> paths) {
                for (var path : paths) {
                    if (path instanceof String s && s.startsWith("$")) {
                        indexedPaths.add(s);
                    }
                }
            } else if (result instanceof ArrayNode arrayNode) {
                for (var pathNode : arrayNode) {
                    var path = pathNode.asText();
                    if (path.startsWith("$")) {
                        indexedPaths.add(path);
                    }
                }
            }
        }

        // Remove parent paths if there are more specific child paths selected
        var minimized = new ArrayList<String>();
        outer:
        for (String p : indexedPaths) {
            for (String q : indexedPaths) {
                if (!p.equals(q) && q.startsWith(p) && (q.length() > p.length()) && (q.charAt(p.length()) == '[')) {
                    // q is a child of p -> drop p
                    continue outer;
                }
            }
            minimized.add(p);
        }

        // Also compute and store normalized filters for later pruning decisions
        var normalizedFilters = new ArrayList<String>();
        for (var filter : filters) {
            var prefixedFilter = filter.startsWith("$") ? filter : "$." + filter;
            normalizedFilters.add(normalizeFilter(prefixedFilter));
        }

        try {
            System.out.println("[DEBUG_LOG] Normalized filters: " + normalizedFilters);
            System.out.println("[DEBUG_LOG] Indexed (minimized) paths: " + minimized);
        } catch (Exception ignore) {}

        return new JsonFilter(minimized, data, normalizedFilters);
    }

    /**
     * Splits a JSON path into its parts.
     * @param path the path to split
     * @return the parts of the path
     */
    private List<String> parsePath(String path) {
        var parts = new ArrayList<String>();

        if (path.startsWith("$")) {
            var currentPath = new StringBuilder();
            var depth = 0;

            for (var i = 1; i < path.length(); i++) {
                var character = path.charAt(i);

                switch (character) {

                    // Begin of new bracket level
                    case '[':
                        depth++;
                        currentPath.append(character);
                        break;

                    // End of bracket level
                    case ']':
                        depth--;
                        currentPath.append(character);

                        // Reached level zero again (this part of the path is complete)
                        if (depth == 0) {
                            parts.add(currentPath.toString());
                            currentPath = new StringBuilder();
                        }
                        break;

                    // Add everything else to the current path
                    default:
                        // We're on level zero, but somehow the current character is not a bracket
                        if (depth == 0) {
                            throw new UnsupportedOperationException("Bracket level zero cannot contain anything else than a bracket.");
                        }

                        currentPath.append(character);
                }
            }
        }


        return parts;
    }

    /**
     * Determines whether the provided JSON path is a property path surrounded by single quotes.
     *
     * @param path the JSON path to be evaluated
     * @return true if the path represents a property path surrounded by single quotes, false otherwise
     */
    private boolean isProperty(String path) {
        // Path parts are expected to be in bracket-notation e.g. ['prop'] or [0]
        return path.startsWith("['");
    }

    /**
     * Removes placeholder nodes (e.g., null values) from the given JSON node. If the node is an object,
     * this method recursively removes placeholders from its children. If the node is an array, it removes
     * null elements and recursively processes its non-null elements.
     *
     * @param node the JsonNode to process and remove placeholders from
     */
    private void removePlaceholders(JsonNode node) {
        if (node.isObject()) {
            node.fields().forEachRemaining(entry -> removePlaceholders(entry.getValue()));
        } else if (node.isArray()) {
            var arrayNode = (ArrayNode) node;

            // Iterate in reverse, so we don't shift indices
            for (int i = arrayNode.size() - 1; i >= 0; i--) {
                JsonNode child = arrayNode.get(i);
                if (child == null || child.isNull()) {
                    arrayNode.remove(i);
                } else {
                    removePlaceholders(child);
                }
            }
        }
    }

    /**
     * Updates the JSON structure specified by the path within the provided root node by setting
     * the target at the specified path to the provided value.
     *
     * @param rootNode the root ObjectNode that serves as the base of the JSON structure to modify
     * @param path the JSONPath-like expression representing the location within the JSON structure
     *             where the value should be set
     * @param value the JsonNode to set at the specified path within the JSON structure
     *
     * @throws UnsupportedOperationException if the provided path attempts to overwrite the root node
     */
    private void setPath(ObjectNode rootNode, String path, JsonNode value) {
        if (path.equals("$")) {
            throw new UnsupportedOperationException("Overwriting the root node is not supported.");
        }

        var pathParts = parsePath(path);
        JsonNode currentNode = rootNode;

        for (int i = 0; i < pathParts.size(); i++) {
            String pathPart = pathParts.get(i);
            boolean isLastPart = (i == pathParts.size() - 1);

            if (isProperty(pathPart)) {
                String unquotedProperty = pathPart.substring(2, pathPart.length() - 2);
                if (!(currentNode instanceof ObjectNode)) {
                    // replace non-object nodes with object to allow setting property
                    // this should not normally happen, but keep it defensive
                    currentNode = objectMapper.createObjectNode();
                }

                if (isLastPart) {
                    ((ObjectNode) currentNode).set(unquotedProperty, value);
                } else {
                    JsonNode intermediateNode = ((ObjectNode) currentNode).get(unquotedProperty);
                    boolean isMissing = intermediateNode == null || intermediateNode.isNull();
                    if (isMissing) {
                        intermediateNode = isProperty(pathParts.get(i + 1)) ? objectMapper.createObjectNode() : objectMapper.createArrayNode();
                        ((ObjectNode) currentNode).set(unquotedProperty, intermediateNode);
                    }
                    currentNode = intermediateNode;
                }
            } else {
                // Array index: strip brackets first
                String unbracketed = pathPart.substring(1, pathPart.length() - 1);
                int index = Integer.parseInt(unbracketed);

                if (!(currentNode instanceof ArrayNode)) {
                    // replace non-array with array
                    ArrayNode newArray = objectMapper.createArrayNode();
                    // If currentNode is an ObjectNode, we cannot infer the key here; this branch should
                    // normally be reached only when parent already created an array node.
                    currentNode = newArray;
                }

                ArrayNode arrayNode = (ArrayNode) currentNode;

                while (arrayNode.size() <= index) {
                    arrayNode.addNull();
                }

                if (isLastPart) {
                    arrayNode.set(index, value);
                } else {
                    JsonNode intermediateNode = arrayNode.get(index);
                    boolean isMissing = intermediateNode == null || intermediateNode.isNull();
                    if (isMissing) {
                        intermediateNode = isProperty(pathParts.get(i + 1)) ? objectMapper.createObjectNode() : objectMapper.createArrayNode();
                        arrayNode.set(index, intermediateNode);
                    }
                    currentNode = intermediateNode;
                }
            }
        }
    }

    /**
     * Generates a filtered representation of the JSON content by applying the specified JSONPath
     * expressions. The method iterates over the defined paths, evaluates each path within the
     * object context, and builds a new JSON node structure containing only the matching elements.
     * Placeholder nodes are removed after evaluation to produce the final filtered result.
     *
     * @return a JsonNode containing the filtered JSON structure based on the specified paths
     */
    public JsonNode asFilteredNode() {
        var filteredNode = objectMapper.createObjectNode();

        for (var path : paths) {
            JsonNode value = objectContext.read(path);
            setPath(filteredNode, path, value);
        }

        removePlaceholders(filteredNode);
        pruneUnspecifiedProperties(filteredNode);
        try {
            System.out.println("[DEBUG_LOG] Filtered JSON: " + filteredNode.toString());
        } catch (Exception ignore) {}
        return filteredNode;
    }

    private static String normalizeFilter(String filter) {
        // Convert dot-notation into bracket-notation to safely handle special chars like '-' and '@'
        if (filter == null || filter.isEmpty()) return filter;
        StringBuilder out = new StringBuilder();
        int i = 0;
        // Ensure starts with '$'
        if (filter.charAt(0) != '$') {
            filter = "$" + (filter.startsWith(".") ? filter : "." + filter);
        }
        // Skip initial '$'
        out.append('$');
        i = 1;
        if (i < filter.length() && filter.charAt(i) == '.') {
            i++; // skip the first dot after $
        }
        StringBuilder token = new StringBuilder();
        for (; i < filter.length(); i++) {
            char c = filter.charAt(i);
            if (c == '.') {
                if (token.length() > 0) {
                    out.append("['").append(token).append("']");
                    token.setLength(0);
                }
            } else if (c == '[') {
                if (token.length() > 0) {
                    out.append("['").append(token).append("']");
                    token.setLength(0);
                }
                // copy predicate/index block verbatim until matching ']'
                int depth = 0;
                while (i < filter.length()) {
                    char cc = filter.charAt(i);
                    out.append(cc);
                    if (cc == '[') depth++;
                    else if (cc == ']') {
                        depth--;
                        if (depth == 0) {
                            break;
                        }
                    }
                    i++;
                }
            } else {
                token.append(c);
            }
        }
        if (token.length() > 0) {
            out.append("['").append(token).append("']");
        }
        return out.toString();
    }
    private void pruneUnspecifiedProperties(JsonNode node) {
        pruneAtPath(node, "$");
    }

    private void pruneAtPath(JsonNode node, String currentPath) {
        if (node == null) return;
        if (node.isObject()) {
            // Determine which children are explicitly allowed under this path from normalized filters
            var allowed = new ArrayList<String>();
            for (String f : normalizedFilters) {
                if (f.startsWith(currentPath)) {
                    var fullParts = parsePath(f);
                    var currentParts = parsePath(currentPath);
                    if (fullParts.size() > currentParts.size()) {
                        String nextPart = fullParts.get(currentParts.size());
                        if (isProperty(nextPart)) {
                            String child = nextPart.substring(2, nextPart.length() - 2);
                            if (!allowed.contains(child)) allowed.add(child);
                        }
                    } else if (fullParts.size() == currentParts.size()) {
                        // Exact match of container itself is requested -> do not prune children at this level
                        allowed.clear();
                        break;
                    }
                }
            }
            var fieldNames = new ArrayList<String>();
            node.fieldNames().forEachRemaining(fieldNames::add);
            for (String fn : fieldNames) {
                if (!allowed.isEmpty() && !allowed.contains(fn)) {
                    ((ObjectNode) node).remove(fn);
                } else {
                    pruneAtPath(node.get(fn), currentPath + "['" + fn + "']");
                }
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                pruneAtPath(node.get(i), currentPath + "[" + i + "]");
            }
        }
    }
}

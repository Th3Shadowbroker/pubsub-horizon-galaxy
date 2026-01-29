package de.telekom.horizon.galaxy.jsonpath;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;
import com.jayway.jsonpath.spi.json.JacksonJsonNodeJsonProvider;
import com.jayway.jsonpath.spi.mapper.JacksonMappingProvider;
import lombok.Getter;

import java.util.ArrayList;
import java.util.List;

public class JsonFilter {

    @Getter
    private final List<String> paths;

    private final DocumentContext objectContext;

    private static final ObjectMapper objectMapper = new ObjectMapper();

    public JsonFilter(List<String> paths, DocumentContext objectContext) {
        this.paths = new ArrayList<>();
        this.objectContext = objectContext;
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
        var parsed = parseOriginal(node);
        var indexedPaths = new ArrayList<String>();

        for (var filter : filters) {
            var prefixedFilter = filter.startsWith("$") ? filter : "$." + filter;
            List<String> paths = parsed.read(prefixedFilter);
            if (paths != null) {
                for (var path : paths) {
                    if (path.startsWith("$")) {
                        indexedPaths.add(path);
                    }
                }
            }
        }

        return new JsonFilter(indexedPaths, parsed);
    }

    /**
     * Parses the given ObjectNode into a DocumentContext using a custom JsonPath configuration to parse the node
     * as a path list, with defaulting path leafs to null.
     *
     * @param node the ObjectNode to be parsed into a DocumentContext
     * @return a DocumentContext representing the parsed JSON content with the applied configuration
     */
    private static DocumentContext parseOriginal(ObjectNode node) {
        var config = Configuration.defaultConfiguration()
                .jsonProvider(new JacksonJsonNodeJsonProvider())
                .mappingProvider(new JacksonMappingProvider())
                .setOptions(
                        Option.AS_PATH_LIST,
                        Option.DEFAULT_PATH_LEAF_TO_NULL
                );

        return JsonPath.using(config).parse(node);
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
     * Creates a blank DocumentContext using a custom JsonPath configuration to parse the node as a path list,
     * suppressing any exceptions.
     *
     * @return a DocumentContext representing an empty JSON object with the applied configuration
     */
    private DocumentContext createBlankContext() {
        var config = Configuration.defaultConfiguration()
                .jsonProvider(new JacksonJsonNodeJsonProvider())
                .mappingProvider(new JacksonMappingProvider())
                .setOptions(
                        Option.AS_PATH_LIST,
                        Option.SUPPRESS_EXCEPTIONS
                );

        return JsonPath.using(config).parse(objectMapper.createObjectNode());
    }

    /**
     * Determines whether the provided JSON path is a property path surrounded by single quotes.
     *
     * @param path the JSON path to be evaluated
     * @return true if the path represents a property path surrounded by single quotes, false otherwise
     */
    private boolean isProperty(String path) {
        var unbracketedPath = path.substring(1, path.length() - 1);
        return unbracketedPath.startsWith("'");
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
            for (var i = arrayNode.size(); i >= 0; i--) {
                if (arrayNode.get(i).isNull()) {
                    arrayNode.remove(i);
                } else {
                    removePlaceholders(arrayNode.get(i));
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

        for (var i = 0; i < pathParts.size() - 1; i++) {
            var pathPart = pathParts.get(i);
            var isLastPart = (i == pathParts.size() - 1);

            // When the part of the path is a property (surrounded by single quotes)
            if (isProperty(pathPart)) {
                var unquotedProperty = pathPart.substring(1, pathPart.length() - 1);

                // If this is the last part of the path, set the property value as this part of the path
                // is the key/the fields name
                if (isLastPart) {
                    assert currentNode instanceof ObjectNode;
                    ((ObjectNode) currentNode).set(unquotedProperty, value);
                }

                // Set the current node to the current part of the path, as we're not at the last part yet
                else {
                    JsonNode intermediateNode = currentNode.get(pathPart);

                    var isMissing = intermediateNode == null || intermediateNode.isNull();
                    if (isMissing) {
                        intermediateNode = isProperty(pathParts.get(i + 1)) ? objectMapper.createObjectNode() : objectMapper.createArrayNode();
                        ((ObjectNode) currentNode).set(unquotedProperty, intermediateNode);
                    }

                    currentNode = intermediateNode;
                }
            }

            // When the part of the path is an array index
            else {
                assert currentNode instanceof ArrayNode;

                var index = Integer.parseInt(pathPart);
                var arrayNode = (ArrayNode) currentNode;

                // To keep index consistency, we add null values as placeholder
                while (arrayNode.size() <= index) {
                    arrayNode.addNull();
                }

                // Write the given value to the array at the given index
                if (isLastPart) {
                    arrayNode.set(index, value);
                }

                // Set the current node to the current part of the path, as we're not at the last part yet
                else {
                    JsonNode intermediateNode = arrayNode.get(index);

                    var isMissing = intermediateNode == null || intermediateNode.isNull();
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
        return filteredNode;
    }

}

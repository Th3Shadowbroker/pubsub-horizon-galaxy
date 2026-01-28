// Copyright 2026 Deutsche Telekom IT GmbH
//
// SPDX-License-Identifier: Apache-2.0

package de.telekom.horizon.galaxy.filters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeType;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jayway.jsonpath.*;
import com.jayway.jsonpath.spi.mapper.JacksonMappingProvider;
import de.telekom.eni.pandora.horizon.kubernetes.resource.SubscriptionTrigger.ResponseFilterMode;
import lombok.extern.slf4j.Slf4j;

import java.util.*;

@Slf4j
public class JsonPathFilters {

    private static final ObjectMapper objectMapper = new ObjectMapper();

    public static JsonNode applyJsonPathResponseFilter(
            List<String> responseFilter,
            ResponseFilterMode filterMode,
            JsonNode jsonEventData
    ) {
        if (Objects.isNull(responseFilter)) {
            return jsonEventData;
        }

        var parseCtx = JsonPath.using(Configuration.defaultConfiguration()
                .jsonProvider(new JsonPathJacksonJsonProvider())
                .mappingProvider(new JacksonMappingProvider())
                .setOptions(
                        Option.SUPPRESS_EXCEPTIONS,
                        Option.DEFAULT_PATH_LEAF_TO_NULL
                ));

        return switch (filterMode) {
            case INCLUDE -> applyIncludeFilter(parseCtx, responseFilter, jsonEventData);
            case EXCLUDE -> applyExcludeFilter(parseCtx, responseFilter, jsonEventData);
            case null -> {
                log.warn("response filter mode is null, defaulting to INCLUDE");
                yield applyIncludeFilter(parseCtx, responseFilter, jsonEventData);
            }
        };
    }

    private static JsonNode applyIncludeFilter(ParseContext parseCtx, List<String> responseFilter, JsonNode data) {
        var eventCtx = parseCtx.parse(data);
        var resultNode = objectMapper.createObjectNode();

        Set<String> allMatchingPaths = new HashSet<>();
        Configuration pathConfig = Configuration.builder()
                .jsonProvider(new com.jayway.jsonpath.spi.json.JacksonJsonProvider())
                .mappingProvider(new JacksonMappingProvider())
                .options(Option.AS_PATH_LIST, Option.SUPPRESS_EXCEPTIONS)
                .build();

        for (String filter : responseFilter) {
            try {
                String filterToUse = filter.startsWith("$") ? filter : "$." + filter;
                Object parsedData = pathConfig.jsonProvider().parse(objectMapper.writeValueAsString(data));
                List<String> paths = JsonPath.using(pathConfig).parse(parsedData).read(filterToUse);
                if (paths != null) {
                    allMatchingPaths.addAll(paths);
                }
            } catch (Exception e) {
                log.debug("Error evaluating JsonPath filter: {}", filter, e);
            }
        }

        List<String> sortedPaths = new ArrayList<>(allMatchingPaths);
        Collections.sort(sortedPaths);

        for (String path : sortedPaths) {
            JsonNode value = eventCtx.read(path);
            setNodeByPath(resultNode, path, value);
        }

        compactArrays(resultNode);

        return resultNode;
    }

    private static void compactArrays(JsonNode node) {
        if (node.isObject()) {
            node.fields().forEachRemaining(entry -> compactArrays(entry.getValue()));
        } else if (node.isArray()) {
            ArrayNode arrayNode = (ArrayNode) node;
            for (int i = arrayNode.size() - 1; i >= 0; i--) {
                if (arrayNode.get(i).isNull()) {
                    arrayNode.remove(i);
                } else {
                    compactArrays(arrayNode.get(i));
                }
            }
        }
    }

    private static void setNodeByPath(ObjectNode root, String path, JsonNode value) {
        if ("$".equals(path)) {
            // Should we support replacing the whole root? Usually not expected in applyIncludeFilter
            return;
        }

        // Canonical paths are like $['a']['b'][0]['c']
        List<String> fragments = parseCanonicalPath(path);
        JsonNode current = root;

        for (int i = 0; i < fragments.size(); i++) {
            String fragment = fragments.get(i);
            boolean isLast = (i == fragments.size() - 1);

            if (fragment.startsWith("[")) {
                // Array index or quoted property
                String content = fragment.substring(1, fragment.length() - 1);
                if (content.startsWith("'")) {
                    // Property: ['foo']
                    String propertyName = content.substring(1, content.length() - 1);
                    if (isLast) {
                        ((ObjectNode) current).set(propertyName, value);
                    } else {
                        JsonNode next = current.get(propertyName);
                        if (next == null || next.isNull()) {
                            next = fragments.get(i + 1).startsWith("[") && !fragments.get(i+1).startsWith("['") 
                                    ? objectMapper.createArrayNode() : objectMapper.createObjectNode();
                            ((ObjectNode) current).set(propertyName, next);
                        }
                        current = next;
                    }
                } else {
                    // Index: [0]
                    int index = Integer.parseInt(content);
                    ArrayNode arrayNode = (ArrayNode) current;
                    while (arrayNode.size() <= index) {
                        arrayNode.addNull();
                    }
                    if (isLast) {
                        arrayNode.set(index, value);
                    } else {
                        JsonNode next = arrayNode.get(index);
                        if (next == null || next.isNull()) {
                            next = fragments.get(i + 1).startsWith("[") && !fragments.get(i+1).startsWith("['")
                                    ? objectMapper.createArrayNode() : objectMapper.createObjectNode();
                            arrayNode.set(index, next);
                        }
                        current = next;
                    }
                }
            }
        }
    }

    private static List<String> parseCanonicalPath(String path) {
        List<String> fragments = new ArrayList<>();
        if (!path.startsWith("$")) return fragments;

        StringBuilder current = new StringBuilder();
        int bracketDepth = 0;
        for (int i = 1; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '[') {
                if (bracketDepth == 0 && !current.isEmpty()) {
                    // This shouldn't happen in canonical paths which use brackets for everything
                }
                bracketDepth++;
                current.append(c);
            } else if (c == ']') {
                bracketDepth--;
                current.append(c);
                if (bracketDepth == 0) {
                    fragments.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(c);
            }
        }
        return fragments;
    }

    private static JsonNode applyExcludeFilter(ParseContext parseCtx, List<String> responseFilter, JsonNode data) {
        var jsonNode = data.deepCopy();
        var filteredCtx = parseCtx.parse(jsonNode);
        responseFilter.forEach(filteredCtx::delete);

        return filteredCtx.json();
    }

}

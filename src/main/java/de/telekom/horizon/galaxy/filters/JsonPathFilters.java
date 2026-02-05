// Copyright 2026 Deutsche Telekom IT GmbH
//
// SPDX-License-Identifier: Apache-2.0

package de.telekom.horizon.galaxy.filters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;
import com.jayway.jsonpath.ParseContext;
import com.jayway.jsonpath.spi.mapper.JacksonMappingProvider;
import de.telekom.eni.pandora.horizon.kubernetes.resource.SubscriptionTrigger.ResponseFilterMode;
import de.telekom.horizon.galaxy.jsonpath.JsonFilter;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Objects;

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
        var jsonFilter = JsonFilter.of((ObjectNode) data, responseFilter);
        return jsonFilter.asFilteredNode();
    }

    private static JsonNode applyExcludeFilter(ParseContext parseCtx, List<String> responseFilter, JsonNode data) {
        var jsonNode = data.deepCopy();
        var filteredCtx = parseCtx.parse(jsonNode);
        responseFilter.forEach(filteredCtx::delete);

        return filteredCtx.json();
    }

}

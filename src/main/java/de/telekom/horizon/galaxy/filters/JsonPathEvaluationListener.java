package de.telekom.horizon.galaxy.filters;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.EvaluationListener;
import org.apache.logging.log4j.util.Strings;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

/**
 * An implementation of {@link EvaluationListener} that supports missing path and creates them if necessary.
 * <b>This listener MUST be initialized once per parsing context and is NOT thread-safe!</b>
 */
public class JsonPathEvaluationListener implements EvaluationListener {

    private final List<Path> paths;

    public JsonPathEvaluationListener() {
        this.paths = new ArrayList<>();
    }

    @Override
    public EvaluationContinuation resultFound(FoundResult foundResult) {
        if (foundResult.path().startsWith("$")) {
            var path = parsePath(foundResult.path());
            paths.add(path);
        }

        return EvaluationContinuation.CONTINUE;
    }

    private Path parsePath(String path) {
        var parentFirstBracket = path.indexOf("[");
        var parentLastBracket = path.indexOf("]");

        var keyFirstBracket = path.lastIndexOf("[");
        var keyLastBracket = path.lastIndexOf("]");

        var keyIsReached = parentFirstBracket == keyFirstBracket &&
                           parentLastBracket == keyLastBracket;

        List<String> parents = new ArrayList<>();
        while (!keyIsReached) {
            var parent = path.substring(parentFirstBracket + 1, parentLastBracket);
            parents.add(parent);

            parentFirstBracket = path.indexOf("[", parentFirstBracket + 1);
            parentLastBracket = path.indexOf("]", parentLastBracket + 1);

            keyIsReached = parentFirstBracket == keyFirstBracket &&
                           parentLastBracket == keyLastBracket;
        }

        return new Path(Collections.unmodifiableList(parents), path.substring(keyFirstBracket + 1, keyLastBracket));
    }

    public DocumentContext makePaths(DocumentContext context) {
        for (var path : paths) {
            var val = context.read(path.toString());
            if (val == null) {
                var isObject = path.isString();
                if (isObject) {
                    context.set(path.toString(), new HashMap<String, Object>());
                } else {
                    context.set(path.toString(), new ArrayList<>());
                }
            }
        }

        return context;
    }

    private record Path(List<String> parents, String key){

        public boolean isString() {
            return key.startsWith("'") && key.endsWith("'");
        }

        public List<String> getUnquotedParents() {
            return parents.stream()
                    .map(
                            parent -> parent.substring(1, parent.length() -1)
                    )
                    .toList();
        }

        public String getUnquotedKey() {
            if (isString()) {
                return key.substring(1, key.length() - 1);
            }
            return key;
        }

        @NotNull
        @Override
        public String toString() {
            return String.format("$.%s.%s", Strings.join(parents, '.'), key);
        }

    }

}

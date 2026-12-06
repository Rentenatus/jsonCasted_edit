/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import static org.testng.Assert.*;
import org.testng.annotations.Test;

/**
 * RED tests for the string-escape asymmetry between parser and writer (CONCEPT_ModelEditor.md §1, found by the
 * scalability probe): the writer escapes {@code "} as {@code \"} and {@code \} as {@code \\}, but the parser
 * ({@code StringParser}) unescapes {@code \\} only - an escaped quote {@code \"} keeps its backslash in the
 * parsed value. Every save therefore adds one backslash per escaped quote: the writer output is NOT a fixpoint
 * of parse+write, backslashes double on every roundtrip.
 *
 * <p>These tests pin the expected behavior; they are RED until the parser unescapes {@code \"} (and {@code \/})
 * like it already does for {@code \\}.
 *
 * @author Janusch Rentenatus
 */
public class StringEscapeRoundTripNGTest {

    /** JSON text: {"s":"a\"b\\c\nd"} - value after correct unescaping: a"b\c&lt;newline&gt;d */
    private static final String JSON_IN = "{\"s\":\"a\\\"b\\\\c\\nd\"}";

    private static String propValue(EditTree tree, String name) {
        final EditNodeObject root = (EditNodeObject) tree.getRoot();
        for (int i = 0; i < root.getChildCount(); i++) {
            if (root.getChildAt(i) instanceof EditNodeProperty p && name.equals(p.getName())) {
                return p.getValue();
            }
        }
        return null;
    }

    /**
     * The parser must unescape {@code \"} to {@code "} (JSON spec), like it already does for {@code \\}.
     * RED today: the value keeps the backslash ({@code a\"b...} instead of {@code a"b...}).
     */
    @Test
    public void testEscapedQuoteIsUnescapedOnParse() throws Exception {
        final EditTree tree = JsonTreeConverter.fromJsonString(JSON_IN, "root");
        assertEquals(propValue(tree, "s"), "a\"b\\c\nd",
                "\\\" must unescape to \", \\\\ to \\, \\n to newline");
    }

    /**
     * Writer output must be a fixpoint of parse+write: write → reparse → write yields the identical string.
     * RED today: each roundtrip doubles the backslashes of escaped quotes.
     */
    @Test
    public void testWriterOutputIsAParseFixpoint() throws Exception {
        final String w1 = EditTreeWriter.toJsonString(JsonTreeConverter.fromJsonString(JSON_IN, "root"));
        final String w2 = EditTreeWriter.toJsonString(JsonTreeConverter.fromJsonString(w1, "root"));
        final String w3 = EditTreeWriter.toJsonString(JsonTreeConverter.fromJsonString(w2, "root"));
        assertEquals(w2, w1, "first roundtrip must already be stable: " + w1 + " vs " + w2);
        assertEquals(w3, w2, "second roundtrip must be stable too");
    }
}

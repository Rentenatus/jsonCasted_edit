/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.jsoncasted.io.AtomicFileWrite;
import de.jare.jsoncasted.io.JsonNodeWriter;
import de.jare.jsoncasted.lang.JsonNode;
import de.jare.jsoncasted.lang.JsonNodeType;
import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;

/**
 * Writes an {@link EditTree} back to wood JSON - the counterpart of {@link JsonTreeConverter}. Field level annotations
 * are flattened into their composite keys ({@code "@doc:profile"} at the object level), object level annotations keep
 * their simple keys. Every annotation is persistent - nothing is filtered on save.
 *
 * <p>{@link #toJsonFile} streams the tree into a temp file next to the target (never as one heap
 * string), aborts past {@link AtomicFileWrite#maxOutputBytes()} and atomically renames on success;
 * {@link #toJsonString} stays as the in-memory convenience for tests and small trees.
 *
 * @author Janusch Rentenatus
 */
public final class EditTreeWriter {

    private static final String INDENT = "    ";

    private EditTreeWriter() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Serializes the tree to a wood JSON string.
     *
     * @param tree the edit tree to serialize
     * @return the wood JSON representation of the tree
     */
    public static String toJsonString(EditTree tree) {
        final StringWriter sw = new StringWriter();
        try {
            writeTree(tree, sw);
        } catch (IOException e) {
            throw new UncheckedIOException(e); // a StringWriter never throws
        }
        return sw.toString();
    }

    /**
     * Serializes the tree to a wood JSON file (UTF-8).
     *
     * @param target the file to write
     * @param tree the edit tree to serialize
     * @throws IOException if the file cannot be written
     */
    public static void toJsonFile(File target, EditTree tree) throws IOException {
        // streaming + guarded + atomic: the tree is written straight into a temp file next to
        // the target (never as one heap string), aborted past MAX_OUTPUT_BYTES, then renamed
        AtomicFileWrite.write(target.toPath(), out -> {
            final Writer w = new OutputStreamWriter(out, StandardCharsets.UTF_8);
            writeTree(tree, w);
            w.flush();
        });
    }

    /**
     * Streams the whole tree into the given writer: wood model/providers/definitions header, then
     * the root object members.
     */
    private static void writeTree(EditTree tree, Writer out) throws IOException {
        out.append("{\n");
        writeWoodModel(tree, out);
        final String woodScriptEntry = woodScriptEntry(tree);
        if (woodScriptEntry != null) {
            out.append(woodScriptEntry);
        }
        writeWoodProviders(tree, out);
        writeWoodDefinitions(tree, out);
        writeObjectMembers((EditNodeObject) tree.getRoot(), 1, out);
        out.append("}\n");
    }

    /**
     * Writes the {@code _woodModel} entry when the tree carries a loaded descriptor and a description file path, so a
     * saved file finds its description again on reload.
     */
    private static void writeWoodModel(EditTree tree, Writer out) throws IOException {
        final JsonModelDescriptor descriptor = tree.getJsonModelDescriptor();
        final String descPath = tree.getDescriptionFilePath();
        if (descriptor == null || descPath == null || descPath.isBlank()) {
            return;
        }
        out.append(INDENT).append("\"_woodModel\": { \"name\": \"");
        escape(descriptor.getModelName(), out);
        out.append("\", \"fileName\": \"");
        escape(descPath, out);
        out.append("\" },\n");
    }

    /**
     * Writes the wood metadata members of an object node: its identity ({@code _woodObjectId}) and, for a reference
     * stub, its link target ({@code _woodLink}). Identity members come first, like the jsonCasted writer does for
     * shared objects. A reference stub has no field children, so the link is its only member.
     *
     * @param node the object node
     * @param depth the indentation depth
     * @param first whether no member was written before
     * @param out the target buffer
     * @return whether no member was written after this call
     */
    private static boolean writeWoodMeta(EditNodeObject node, int depth, boolean first, Writer out) throws IOException {
        if (node.getObjektId() != null && !node.getObjektId().isEmpty()) {
            if (!first) {
                out.append(",\n");
            }
            out.append(indent(depth)).append("\"_woodObjectId\": \"").append(node.getObjektId()).append("\"");
            first = false;
        }
        if (node.isLinkReference()) {
            if (!first) {
                out.append(",\n");
            }
            out.append(indent(depth)).append("\"_woodLink\": \"");
            escape(node.getLinkTarget(), out);
            out.append("\"");
            first = false;
        }
        return first;
    }

    /**
     * Writes the {@code _woodDefinitions} section with the air objects of the linking set: objects that are still
     * referenced but no longer hang in the tree (deleted at edit level, held by the linking set). Objects without any
     * reference are dropped - otherwise every delete-and-undo cycle would leave a zombie definition behind. Objects
     * that hang in the tree (including a visible _woodDefinitions array from the import) are not duplicated here.
     *
     * @param tree the edit tree
     * @param out the target buffer
     */
    /**
     * Writes the captured {@code _woodProviders} member of the tree - the file level wiring metadata the
     * import keeps verbatim (the fix of the provider round trip gap: a save may never strip the bundle
     * wiring). The entries serialize in the flat member style of the wood writer: every entry one line
     * with its scalar members.
     *
     * @param tree the edit tree
     * @param out the target buffer
     */
    private static void writeWoodProviders(EditTree tree, Writer out) throws IOException {
        final JsonNode providers = tree.getProvidersNode();
        final List<JsonNode> entries = providers != null ? providers.asArray() : null;
        if (entries == null || entries.isEmpty()) {
            return;
        }
        out.append(INDENT).append("\"_woodProviders\": [\n");
        boolean first = true;
        for (JsonNode entry : entries) {
            if (!first) {
                out.append(",\n");
            }
            first = false;
            out.append(INDENT).append(INDENT).append("{ ");
            final Map<String, JsonNode> members = entry.asObjectValues();
            boolean memberFirst = true;
            if (members != null) {
                for (Map.Entry<String, JsonNode> member : members.entrySet()) {
                    if (!memberFirst) {
                        out.append(", ");
                    }
                    memberFirst = false;
                    out.append("\"");
                    escape(member.getKey(), out);
                    out.append("\": ");
                    writeProviderMemberValue(member.getValue(), out);
                }
            }
            out.append(" }");
        }
        out.append("\n").append(INDENT).append("],\n");
    }

    /**
     * One member value of a provider entry: scalars serialize in their JSON type (strings quoted and
     * escaped, numbers and booleans raw). A nested value cannot appear in the provider model
     * (synonym, filename - both strings); if a file still carries one, it is written as its text so
     * the entry stays visible and diagnosable instead of silently dropped.
     *
     * @param value the provider member value
     * @param out the target buffer
     */
    private static void writeProviderMemberValue(JsonNode value, Writer out) throws IOException {
        if (value == null) {
            out.append("null");
            return;
        }
        switch (value.getType() == null ? JsonNodeType.STRING : value.getType()) {
            case LONG, NUMBER -> out.append(value.asText());
            case BOOLEAN -> out.append(Boolean.TRUE.equals(value.asBoolean()) ? "true" : "false");
            default -> {
                out.append("\"");
                escape(value.asText(), out);
                out.append("\"");
            }
        }
    }

    private static void writeWoodDefinitions(EditTree tree, Writer out) throws IOException {
        final EditLinkingSet linkingSet = tree.getLinkingSet();
        if (linkingSet == null) {
            return;
        }
        final java.util.Set<EditNodeAbstract> reachable = new java.util.HashSet<>();
        collectReachable(tree.getRoot(), reachable);

        final List<EditNodeAbstract> detached = new java.util.ArrayList<>();
        for (Map.Entry<String, EditNodeAbstract> entry : linkingSet.getObjectIdMap().entrySet()) {
            final EditNodeAbstract candidate = entry.getValue();
            if (candidate == null || reachable.contains(candidate)) {
                continue;
            }
            if (!isReferencedFromTree(linkingSet, entry.getKey(), reachable)) {
                continue; // not referenced from the exported tree: drop the zombie
            }
            detached.add(candidate);
        }
        if (detached.isEmpty()) {
            return;
        }

        out.append(INDENT).append("\"_woodDefinitions\": [\n");
        boolean first = true;
        for (EditNodeAbstract node : detached) {
            if (!first) {
                out.append(",\n");
            }
            if (!(node instanceof EditNodeObject obj)) {
                // a detached array definition keeps its <"id">[...] notation
                out.append(INDENT);
                writeElement(node, 1, out);
                first = false;
                continue;
            }
            out.append(INDENT).append("{ ");
            boolean memberFirst = true;
            if (obj.getCastName() != null && !obj.getCastName().isEmpty()) {
                out.append("\"_class\": \"");
                escape(obj.getCastName(), out);
                out.append("\"");
                memberFirst = false;
            }
            memberFirst = writeWoodMeta(obj, 0, memberFirst, out);
            // a detached reference stub has no members beyond the link
            if (!obj.isLinkReference()) {
                writeInlineMembers(obj, memberFirst, out);
            }
            out.append(" }");
            first = false;
        }
        out.append("\n").append(INDENT).append("],\n");
    }

    /**
     * Writes the field members of an object inline (single line, wood style) - used for definition entries.
     *
     * @param node the object node
     * @param first whether no member was written before
     * @param out the target buffer
     */
    private static void writeInlineMembers(EditNodeObject node, boolean first, Writer out) throws IOException {
        for (int i = 0; i < node.getChildCount(); i++) {
            if (!(node.getChildAt(i) instanceof EditNodeProperty prop)) {
                continue;
            }
            if (prop instanceof EditNodeAnnotation) {
                continue;
            }
            if (!first) {
                out.append(", ");
            }
            out.append(prop.getName()).append(": ");
            writeScalar(prop, out);
            first = false;
        }
    }

    /**
     * Checks whether at least one reference stub pointing at the given target is itself part of the tree. Only those
     * references exist in the exported document, so only they justify a definition entry for a detached object.
     *
     * @param linkingSet the linking set
     * @param linkTarget the qualified link target key
     * @param reachable the identity set of tree nodes
     * @return true when a reachable stub references the target
     */
    private static boolean isReferencedFromTree(EditLinkingSet linkingSet, String linkTarget,
            java.util.Set<EditNodeAbstract> reachable) {
        for (EditNodeAbstract reference : linkingSet.getReferencesTo(linkTarget)) {
            if (reachable.contains(reference)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Collects all nodes reachable from the root, so detached objects in the linking set can be told apart from
     * tree members.
     *
     * @param node the current node
     * @param reachable the identity set to fill
     */
    private static void collectReachable(EditNodeAbstract node, java.util.Set<EditNodeAbstract> reachable) {
        if (node == null || !reachable.add(node)) {
            return;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            if (node.getChildAt(i) instanceof EditNodeAbstract child) {
                collectReachable(child, reachable);
            }
        }
    }

    /**
     * Writes the members of an object node (the root or an element object) in child order: field level annotations are
     * flattened to their composite key right before their field, object level annotations keep their position.
     */
    private static void writeObjectMembers(EditNodeObject node, int depth, Writer out) throws IOException {
        boolean first = writeWoodMeta(node, depth, true, out);
        for (int i = 0; i < node.getChildCount(); i++) {
            if (!(node.getChildAt(i) instanceof EditNodeProperty prop)) {
                continue;
            }
            if (prop instanceof EditNodeAnnotation ann) {
                first = writeObjectLevelAnnotation(node, ann, depth, first, out);
                continue;
            }
            first = writeFieldAnnotations(prop, depth, first, out);
            first = writeProperty(prop, prop.getName(), false, depth, first, out);
        }
    }

    /**
     * Writes an object level annotation (simple key or orphan composite anchor).
     */
    private static boolean writeObjectLevelAnnotation(EditNodeObject owner, EditNodeAnnotation ann, int depth,
            boolean first, Writer out) throws IOException {
        return writeProperty(ann, ann.getName(), ann.isComposite(), depth, first, out);
    }

    /**
     * Writes the annotation children of a field property as composite keys.
     */
    private static boolean writeFieldAnnotations(EditNodeProperty fieldProp, int depth, boolean first, Writer out) throws IOException {
        for (int i = 0; i < fieldProp.getChildCount(); i++) {
            if (!(fieldProp.getChildAt(i) instanceof EditNodeAnnotation ann)) {
                continue;
            }
            // The composite target is structural: the display name of the
            // annotation already is the composite key.
            writeProperty(ann, ann.getName(), ann.isComposite(), depth, first, out);
            first = false;
        }
        return first;
    }

    /**
     * Writes a property (or annotation) with the given key. Composite keys are quoted because of the separator; plain
     * keys stay unquoted in the wood style.
     */
    private static boolean writeProperty(EditNodeProperty prop, String key, boolean quotedKey, int depth,
            boolean first, Writer out) throws IOException {
        if (!first) {
            out.append(",\n");
        }
        out.append(indent(depth)).append(quotedKey ? "\"" + key + "\"" : key).append(": ");
        writeValue(prop, depth, out);
        return false;
    }

    /**
     * Writes the value of a property: an array of elements, a nested object or a typed scalar.
     */
    private static void writeValue(EditNodeProperty prop, int depth, Writer out) throws IOException {
        final JsonNodeType type = prop.getType();
        if (type == JsonNodeType.ARRAY) {
            writeWoodIdNotation(prop.getObjektId(), out);
            if (countElements(prop, true) == 0) {
                out.append("[]"); // empty array: no line break after the opening bracket
                return;
            }
            out.append("[\n");
            boolean first = true;
            for (int i = 0; i < prop.getChildCount(); i++) {
                final EditNode child = prop.getChildAt(i);
                if (!(child instanceof EditNodeAbstract elem)) {
                    continue;
                }
                // Annotation children of a field node are no collection
                // elements - they are flattened into composite keys.
                if (child instanceof EditNodeAnnotation) {
                    continue;
                }
                if (!first) {
                    out.append(",\n");
                }
                writeElement(elem, depth + 1, out);
                first = false;
            }
            out.append('\n').append(indent(depth)).append(']');
            return;
        }
        if (type == JsonNodeType.OBJECT) {
            writeObjectChild(prop, depth, out);
            return;
        }
        writeScalar(prop, out);
    }

    /**
     * Writes the single object child of an object-valued property as a nested object.
     */
    private static void writeObjectChild(EditNodeProperty prop, int depth, Writer out) throws IOException {
        for (int i = 0; i < prop.getChildCount(); i++) {
            if (prop.getChildAt(i) instanceof EditNodeObject obj) {
                writeObject(obj, depth, out);
                return;
            }
        }
        out.append("{ }");
    }

    /**
     * Writes the wood id notation in angle brackets in front of a literal, e.g. {@code <"7">}: the identity of an
     * array that is shared between several fields. A null or empty id writes nothing.
     *
     * @param rawId the raw id text of the array identity
     * @param out the target buffer
     */
    private static void writeWoodIdNotation(String rawId, Writer out) throws IOException {
        if (rawId == null || rawId.isEmpty()) {
            return;
        }
        out.append('<').append('"');
        escape(rawId, out);
        out.append('"').append('>');
    }

    /**
     * Writes one array element: a nested array, an object or a scalar row.
     */
    private static void writeElement(EditNodeAbstract elem, int depth, Writer out) throws IOException {
        if (elem instanceof EditNodePropertyArr arr) {
            writeWoodIdNotation(arr.getObjektId(), out);
            if (countElements(arr, false) == 0) {
                out.append("[]"); // empty array: no line break after the opening bracket
                return;
            }
            out.append("[\n");
            boolean first = true;
            for (int i = 0; i < arr.getChildCount(); i++) {
                if (!(arr.getChildAt(i) instanceof EditNodeAbstract inner)) {
                    continue;
                }
                if (!first) {
                    out.append(",\n");
                }
                writeElement(inner, depth + 1, out);
                first = false;
            }
            out.append('\n').append(indent(depth)).append(']');
            return;
        }
        if (elem instanceof EditNodeObject obj) {
            if (obj.isLinkReference() && obj.getChildCount() == 0) {
                out.append('<').append('"');
                escape(obj.getLinkTarget(), out);
                out.append('"').append('>');
                return;
            }
            if (obj.getChildCount() == 0 && !obj.isLinkReference() && obj.getObjektId() == null) {
                writeRowValue(obj, out);
                return;
            }
            writeObject(obj, depth, out);
            return;
        }
        if (elem instanceof EditNodeProperty rowProp) {
            writeScalar(rowProp, out);
        }
    }

    /**
     * Writes an object node with its members.
     */
    private static void writeObject(EditNodeObject obj, int depth, Writer out) throws IOException {
        out.append("{\n");
        writeObjectMembers(obj, depth + 1, out);
        out.append('\n').append(indent(depth)).append('}');
    }

    /**
     * Writes the primitive value of a property according to its JSON node type: strings are quoted, numbers and
     * booleans stay raw, a missing value becomes null.
     */
    private static void writeScalar(EditNodeProperty prop, Writer out) throws IOException {
        final String value = prop.getValue();
        final JsonNodeType type = prop.getType();
        if (value == null) {
            out.append("null");
            return;
        }
        if (type == JsonNodeType.STRING || type == JsonNodeType.NULL) {
            out.append('"');
            escape(value, out);
            out.append('"');
            return;
        }
        if (type == JsonNodeType.LONG || type == JsonNodeType.NUMBER || type == JsonNodeType.BOOLEAN) {
            out.append(value);
            return;
        }
        out.append('"');
        escape(value, out);
        out.append('"');
    }

    /**
     * Writes a scalar row of an array. Rows carry no JSON node type in the tree, so the cast decides: a row parsed as
     * String is quoted, everything else is written raw when it looks like a number or a boolean and quoted otherwise.
     */
    private static void writeRowValue(EditNodeObject row, Writer out) throws IOException {
        final String value = row.getValue();
        if (value == null) {
            out.append("null");
            return;
        }
        if ("String".equals(row.getCastName())) {
            out.append('"');
            escape(value, out);
            out.append('"');
            return;
        }
        if (isNumberOrBoolean(value)) {
            out.append(value);
            return;
        }
        out.append('"');
        escape(value, out);
        out.append('"');
    }

    /**
     * Checks whether the given value looks like a raw JSON number or boolean.
     */
    private static boolean isNumberOrBoolean(String value) {
        if ("true".equals(value) || "false".equals(value)) {
            return true;
        }
        return value.matches("-?[0-9]+(\\.[0-9]+)?([eE][+-]?[0-9]+)?");
    }

    /**
     * Appends the JSON-escaped form of the given string.
     */
    private static void escape(String value, Writer out) throws IOException {
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            switch (c) {
                case '"' ->
                    out.append("\\\"");
                case '\\' ->
                    out.append("\\\\");
                case '\n' ->
                    out.append("\\n");   // escaped as text, not the raw control char (was: raw newline in the file)
                case '\r' ->
                    out.append("\\r");
                case '\t' ->
                    out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
    }

    /**
     * Counts the element children of a node (the ones the array writer would write as elements).
     *
     * @param node the array/property node
     * @param skipAnnotations true when annotation children are flattened into composite keys instead
     */
    private static int countElements(EditNodeAbstract node, boolean skipAnnotations) {
        int n = 0;
        for (int i = 0; i < node.getChildCount(); i++) {
            final Object child = node.getChildAt(i);
            if (child instanceof EditNodeAbstract && !(skipAnnotations && child instanceof EditNodeAnnotation)) {
                n++;
            }
        }
        return n;
    }
    private static String indent(int depth) {
        return INDENT.repeat(depth);
    }

    private static String woodScriptEntry(EditTree tree) {
        final JsonNode woodScript = tree.getWoodScriptNode();
        if (woodScript == null) {
            return null;
        }
        final String json;
        try {
            json = JsonNodeWriter.writeToString(woodScript);
        } catch (Exception e) {
            throw new UncheckedIOException("could not serialize _woodScript: " + e.getMessage(), new IOException(e));
        }
        return INDENT + "\"_woodScript\": " + json + ",\n";
    }
}

/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which
 * accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.jsoncasted.editor;

import de.jare.jsoncasted.editor.clipboard.ClipboardManager;
import de.jare.jsoncasted.editor.clipboard.ClipboardStash;
import de.jare.jsoncasted.editor.command.CopyToStashCommand;
import de.jare.jsoncasted.editor.core.EditNode;
import de.jare.jsoncasted.editor.core.EditNodeAbstract;
import de.jare.jsoncasted.editor.core.EditNodeObject;
import de.jare.jsoncasted.editor.core.EditStringEvaluator;
import de.jare.jsoncasted.editor.core.EditTree;
import de.jare.jsoncasted.editor.core.JsonTreeConverter;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import de.jare.jsoncasted.model.item.JsonAnnotation;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertSame;
import org.testng.annotations.Test;

/**
 * Minted display text and type survival on clipboard snapshots: a stash copy is model-less, so the
 * {@code @editString} label (e.g. {@code map[${size}]}) is minted into the snapshot at copy time, and the
 * type descriptor itself survives {@code deepCopy} so templates still resolve where the type is known.
 *
 * @author Janusch Rentenatus
 */
public class MintDisplayNGTest {

    private static final String JSON = """
            {
              "_woodObjectId": 1,
              "describedTypes": {
                "SomeType": { "typeName": "SomeType" }
              }
            }
            """;

    private EditNodeObject mapContainer(EditTree tree) {
        for (int i = 0; i < tree.getRoot().getChildCount(); i++) {
            EditNode c = tree.getRoot().getChildAt(i);
            if (c instanceof EditNodeAbstract a && "describedTypes".equals(a.getName())
                    && a.getChildCount() > 0 && a.getChildAt(0) instanceof EditNodeObject) {
                return (EditNodeObject) a.getChildAt(0);
            }
        }
        return null;
    }

    @Test
    public void copyMintsDisplayTextAndKeepsTypeDescriptor() throws Exception {
        EditTree tree = JsonTreeConverter.fromJsonString(JSON, "test");
        EditNodeObject map = mapContainer(tree);
        assertNotNull(map, "map container found");

        JsonTypeDescriptor type = new JsonTypeDescriptor("de.jare.jsoncasted.lang.JsonInstance<X>");
        type.addAnnotation(JsonAnnotation.editString("map[${size}]"));
        map.setJsonType(type);
        assertEquals(EditStringEvaluator.displayTextWithoutId(map), "map[1]");

        ClipboardManager clipboard = new ClipboardManager();
        clipboard.createStash("s");
        CopyToStashCommand cmd = new CopyToStashCommand(clipboard, "s", map);
        assertNotNull(cmd.execute(tree, false));

        ClipboardStash stash = clipboard.getStash("s");
        assertNotNull(stash);
        assertEquals(stash.getNodes().length, 1);
        EditNodeAbstract snap = stash.getNodes()[0];

        assertSame(((EditNodeObject) snap).getJsonType(), map.getJsonType(),
                "the type descriptor (with @editString) survives deepCopy into the stash");
        assertEquals(snap.getMintedDisplay(), "map[1]",
                "the display text is minted at copy time (map[${size}] with size 1)");
        // the minted text also travels with further copies of the snapshot
        EditNodeAbstract copy2 = snap.deepCopy(false);
        assertEquals(copy2.getMintedDisplay(), "map[1]", "minted text survives a further deepCopy");
    }

    @Test
    public void mintDisplayUsesNameChildWithoutWoodId() throws Exception {
        EditTree tree = JsonTreeConverter.fromJsonString(JSON, "test");
        EditNodeObject root = (EditNodeObject) tree.getRoot();
        root.setObjektId("7");
        // no template, no name child -> plain name; the wood id must NOT be minted
        EditStringEvaluator.mintDisplay(root);
        assertEquals(root.getMintedDisplay(), "test", "no wood id in the minted text");

        // a fresh object without minting has no minted text
        assertNull(new EditNodeObject("plain").getMintedDisplay(), "unset stays null");
    }
}

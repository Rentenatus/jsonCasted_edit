/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.jsonconfig.def.JsonConfigDefinition;
import static org.testng.Assert.*;
import org.testng.annotations.Test;

/**
 * Wood meta terms (e.g. {@code _woodDefinitions}) are structural content, not model fields: they stay visible
 * in the tree but are exempt from model checking during hard and soft parse - no ERROR, no WARNING.
 */
public class WoodMetaTermParseNGTest {

    @Test
    public void woodDefinitionsIsNotAParseError() throws Exception {
        final EditNodeObject root = new EditNodeObject("seedConfig");
        final EditNodeProperty defs = new EditNodeProperty("_woodDefinitions");
        root.addChild(defs, new EditTimes());
        final EditNodeObject defObj = new EditNodeObject("Object", "{...}");
        defs.addChild(defObj, new EditTimes());
        final EditNodeProperty defField = new EditNodeProperty("someDefinitionEntry");
        defObj.addChild(defField, new EditTimes());
        defField.setValue("x");
        // control: a genuinely unknown field on the root
        final EditNodeProperty unknown = new EditNodeProperty("noSuchField");
        root.addChild(unknown, new EditTimes());

        final EditTree tree = new EditTree(root, new EditTimes());
        root.setCastName("de.jare.jsonconfig.item.ConfigRoot");
        tree.setJsonModelDescriptor(JsonConfigDefinition.getInstance().getDescriptor());
        waitForParser(tree);

        assertNotSame(defs.getEditStatus(), EditStatus.ERROR,
                "_woodDefinitions must not be a parse error: " + defs.getEditMessage());
        assertNotSame(defObj.getEditStatus(), EditStatus.ERROR,
                "the definitions value object must not error: " + defObj.getEditMessage());
        assertNotSame(defField.getEditStatus(), EditStatus.ERROR,
                "children of a meta node must not error either: " + defField.getEditMessage());
        assertEquals(unknown.getEditStatus(), EditStatus.ERROR,
                "control: a genuinely unknown field still errors");
    }

    private static void waitForParser(EditTree tree) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (tree.getParseQueue().isEmpty() && tree.getPendingNodes().isEmpty()) {
                Thread.sleep(150);
                if (tree.getParseQueue().isEmpty() && tree.getPendingNodes().isEmpty()) {
                    return;
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Parser did not settle within the timeout");
    }
}

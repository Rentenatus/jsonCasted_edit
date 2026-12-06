/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.jsoncasted.editor;

import de.jare.jsoncasted.editor.core.EditNode;
import de.jare.jsoncasted.editor.core.EditNodeObject;
import de.jare.jsoncasted.editor.core.EditNodeProperty;
import de.jare.jsoncasted.editor.core.EditTree;

/**
 * Shared helpers for the jsonCasted_edit tests (previously copied into every test class): waiting for the
 * asynchronous on-the-fly parser to settle and finding child properties by name.
 *
 * @author Janusch Rentenatus
 */
public final class EditTreeTestSupport {

    private EditTreeTestSupport() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Waits until the edit tree's parse queue and pending nodes are empty (the on-the-fly parser works
     * asynchronously; tests must not read resolved state before it settled).
     *
     * @param tree the edit tree
     * @throws InterruptedException if interrupted while waiting
     * @throws AssertionError when the parser does not settle within the timeout
     */
    public static void waitForParser(EditTree tree) throws InterruptedException {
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

    /**
     * Finds the direct child property of an object node by name.
     *
     * @param owner the parent object
     * @param name the property name
     * @return the property, or null
     */
    public static EditNodeProperty childProperty(EditNodeObject owner, String name) {
        for (EditNode child : owner.getChildren()) {
            if (child instanceof EditNodeProperty prop && name.equals(prop.getName())) {
                return prop;
            }
        }
        return null;
    }
}

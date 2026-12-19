/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core.validation;

import de.jare.jsoncasted.editor.core.EditNode;
import de.jare.jsoncasted.editor.core.EditNodeObject;
import de.jare.jsoncasted.editor.core.EditTree;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import java.util.HashSet;
import java.util.Set;

/**
 * Validator for external (imported) types (dependent-models.md §11, diagnostic code
 * {@code model.externalType.embedded}): a clone of a type imported from another model (origin EXTERNAL or
 * DEEP_EXTERNAL) - its structure is visible, but the importing model must never embed/build it inline. An external-typed object node
 * that is not a link reference stub is such an embedding and reported as WARNING; the correct form is a
 * {@code _woodLink} stub pointing at the id of the already deserialized object of the exporting model.
 *
 * @author Janusch Rentenatus
 */
public class ExternalTypeEmbeddingValidator implements EditTreeValidator {

    public static final String CODE = "model.externalType.embedded";

    @Override
    public void validate(EditTree tree, ValidationContext context) {
        walk(tree.getRoot(), context, new HashSet<>());
    }

    private static void walk(EditNode node, ValidationContext context, Set<EditNode> visited) {
        if (node == null || !visited.add(node)) {
            return;
        }
        if (node instanceof EditNodeObject obj && !obj.isLinkReference()) {
            final JsonTypeDescriptor type = obj.getJsonType();
            if (type != null && type.isExternal()) {
                context.addWarning(CODE,
                        "Object '" + obj.getName() + "' of external type '" + type.getTypeName()
                        + "' is embedded inline - import it as a _woodLink reference instead",
                        obj);
            }
        }
        context.pushPath(node);
        for (int i = 0; i < node.getChildCount(); i++) {
            walk(node.getChildAt(i), context, visited);
        }
        context.popPath();
    }

}

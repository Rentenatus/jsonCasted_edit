/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core.validation;

import de.jare.jsoncasted.editor.core.EditNode;
import de.jare.jsoncasted.editor.core.EditNodeAbstract;
import de.jare.jsoncasted.editor.core.EditNodeObject;
import de.jare.jsoncasted.editor.core.EditTree;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import java.util.HashSet;
import java.util.Set;

/**
 * Validator for the wood id at birth of PUBLIC types (dependent-models.md §6, diagnostic code
 * {@code model.woodId.missingOnPublicType}): an instance of a type that is explicitly PUBLIC must carry a
 * {@code _woodObjectId} - the editor assigns it when the node is born (EditTree.addChild) and the writer
 * guarantees it when serializing. A PUBLIC object without an id would be invisible to linking (z. B. a Tarif,
 * that can never be referenced), so a missing id is a modelling error and reported as ERROR.
 *
 * <p>Phase 2 (deserialization) is a pure consumer and assigns no ids; this validator is where a violation of
 * the modelling shows up. PROTECTED types (the default) are containment-inline and need no id.</p>
 *
 * @author Janusch Rentenatus
 */
public class PublicTypeWoodIdValidator implements EditTreeValidator {

    public static final String CODE = "model.woodId.missingOnPublicType";

    @Override
    public void validate(EditTree tree, ValidationContext context) {
        walk(tree.getRoot(), tree, context, new HashSet<>());
    }

    private static void walk(EditNode node, EditTree tree, ValidationContext context, Set<EditNode> visited) {
        if (node == null || !visited.add(node)) {
            return;
        }
        if (node instanceof EditNodeObject obj) {
            final JsonTypeDescriptor type = obj.getJsonType();
            final String id = obj.getObjektId();
            // link stubs carry a linkTarget, not an own id; external ghosts are linked, never owned by this tree
            if (type != null && type.isPublic() && !type.isExternal() && !obj.isLinkReference()
                    && (id == null || id.isBlank())) {
                context.addError(CODE,
                        "Object '" + obj.getName() + "' of PUBLIC type '" + type.getTypeName()
                        + "' has no wood object id - PUBLIC instances get their id at birth",
                        obj);
            }
        }
        context.pushPath(node);
        for (int i = 0; i < node.getChildCount(); i++) {
            walk(node.getChildAt(i), tree, context, visited);
        }
        context.popPath();
    }

}

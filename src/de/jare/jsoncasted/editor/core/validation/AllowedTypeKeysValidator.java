/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which
 * accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core.validation;

import de.jare.jsoncasted.editor.core.AnnotationKeys;
import de.jare.jsoncasted.editor.core.EditLinkingSet;
import de.jare.jsoncasted.editor.core.EditNode;
import de.jare.jsoncasted.editor.core.EditNodeAbstract;
import de.jare.jsoncasted.editor.core.EditNodeObject;
import de.jare.jsoncasted.editor.core.EditNodeProperty;
import de.jare.jsoncasted.editor.core.EditTree;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Validator for the repository restriction annotation {@code @allowedTypeKeys} (repositories-konzept.md,
 * diagnostic code {@code model.allowedTypeKeys}): every element of an array property restricted by the parent
 * object's annotation must carry an effective type key contained in the allowed list. The effective type of an
 * embedded element is its cast name (fallback: its resolved type), of a link reference the cast name of the
 * resolved target. Unresolvable links are skipped here - {@link WoodLinkValidator} reports them as dangling.
 *
 * <p>The restriction is interpreted only in hard parse mode: {@link EditNodeProperty#getAllowedTypeKeys()}
 * returns an empty list while the field is unresolved (soft parse), so nothing is flagged without a model.</p>
 *
 * @author Janusch Rentenatus
 */
public class AllowedTypeKeysValidator implements EditTreeValidator {

    /** Diagnostic code of this validator. */
    public static final String CODE = "model.allowedTypeKeys";

    @Override
    public void validate(EditTree tree, ValidationContext context) {
        walk(tree.getRoot(), tree, context, new HashSet<>());
    }

    private static void walk(EditNode node, EditTree tree, ValidationContext context,
            Set<EditNode> visited) {
        if (node == null || !visited.add(node)) {
            return;
        }
        if (node instanceof EditNodeProperty property) {
            final List<String> allowed = property.getAllowedTypeKeys();
            if (!allowed.isEmpty()) {
                for (EditNode child : property.getChildren()) {
                    checkElement(child, allowed, tree, context);
                }
            }
        }
        if (node instanceof EditNodeAbstract abs) {
            for (EditNode child : abs.getChildren()) {
                walk(child, tree, context, visited);
            }
        }
    }

    private static void checkElement(EditNode element, List<String> allowed, EditTree tree,
            ValidationContext context) {
        final String effective = effectiveTypeName(element, tree);
        if (effective == null) {
            return; // dangling link or untyped element - not this validator's job
        }
        if (!allowed.contains(effective)) {
            context.addError(CODE,
                    "Element type '" + effective + "' is not allowed by @" + AnnotationKeys.ALLOWED_TYPE_KEYS
                    + " " + allowed,
                    element);
        }
    }

    private static String effectiveTypeName(EditNode element, EditTree tree) {
        if (!(element instanceof EditNodeObject obj)) {
            return null;
        }
        if (obj.isLinkReference()) {
            final String link = obj.getLinkTarget();
            final EditLinkingSet linkingSet = tree.getLinkingSet();
            if (link == null || link.isEmpty() || linkingSet == null) {
                return null;
            }
            final EditNodeAbstract target = linkingSet.findLinkTarget(link);
            return target instanceof EditNodeObject targetObj && targetObj.getCastName() != null
                    ? targetObj.getCastName()
                    : null;
        }
        if (obj.getCastName() != null && !obj.getCastName().isBlank()) {
            return obj.getCastName();
        }
        return obj.getJsonType() != null ? obj.getJsonType().getTypeName() : null;
    }
}

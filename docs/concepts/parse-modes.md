# Parse Modes Concept in the Editor Core (jsonCasted_edit / WoodJsonJack)

## Overview

The editor knows three parse modes per tree (`ParseMode` in `de.jare.jsoncasted.editor.core`,
stored in the `EditTree`, selection per tree via the combo box at the resource label):

- **WITHOUT_SEMANTICS** ("without semantics") - the parser sleeps. No model,
  no type binding, no status colors beyond the structure. Edits only change
  the tree.

- **SOFT_PARSE** ("soft parse") - concurrent parsing via the queue: edits
  are applied, the background parser types later. Tolerance: unknown
  fields are ERROR, free annotations are WARNING, interface types are
  "approximately right" (inherited cast). This is the **supported mode**.

- **HARD_PARSE** ("hard parse") - every change is parsed **synchronously** before
  the calling edit returns. The tree is always in a checked,
  model-valid state. **Not yet supported** - this concept
  describes what belongs to it.

The parser sleeps without a descriptor (`EditTree#parserAsleep`): `WITHOUT_SEMANTICS`
or a missing model let all parse activity rest. Without a model the
combo box is disabled and shows "without semantics".

## Implementation status

| Topic | Status |
|---|---|
| Modes, storage per tree, combo at the resource label | implemented |
| Parser sleeps without model / on WITHOUT | implemented |
| Hard entry rule (tree must be green) | implemented |
| Hard menu structure (submenus per node kind) | implemented (advisor, popup, main menu) |
| Sync rule incl. propagation bug | open (section 5) |
| Break dialog | implemented for paste (dry-run oracle, 6.4-6.6), generally open |
| Value/name editing in hard mode | open (section 7) |

## 1. Modes and storage

- The mode is a property **of one tree** (`EditTree#parseMode`), not
  of a resource or the window. Every editor tab has its own selection.

- Without a descriptor the tree enforces `WITHOUT_SEMANTICS`: the combo box is
  disabled, the mode is set automatically on descriptor load.

- The soft mode is the working mode for prototyping and rework; the
  hard mode is the "only build the right thing" mode for disciplined
  filling of a model.

## 2. Hard entry rule (implemented)

Selecting "hard parse" first checks whether **every** node of the tree carries
the edit status OKAY.

- If a status is not okay, a message appears (English):

  > "The tree has parse problems. The N parse problems are listed in the search
  > results. Please fix the parse errors first."

  and the mode falls back to "soft parse". The affected nodes are published
  as "parse problems" in the search-result list.
- Without a model, hard is not selectable (box disabled).

## 3. Guiding principle of hard mode

**Prevent instead of repair.** The soft mode allows every action and
colors afterwards. The hard mode must **prevent beforehand** the action that
would break the model-valid state, or offer the user to consciously switch to
soft mode. A half-valid state (action stands, error comes later) is not an
admissible result in hard mode.

From this follow three lines of defense:

1. **Menu structure**: the menu only offers what the model allows at the selected
   node (section 4). What is not offered cannot be clicked.

2. **Enablement**: what the structure allows but the model forbids is
   grayed out (`check()`/`CommandAvailability` feeds the enablement).

3. **Break dialog**: if something still breaks (section 6).

## 4. Hard menu structure (open)

In soft mode the popup is a structure tool ("build any node, the parser
sorts it out later"). In hard mode it is a model tool:
every offered entry is guaranteed to lead to a valid state.
"Add child" becomes a submenu of the permissible types, existing ones hidden.

### 4.1 Object (resolved type)

- Submenu **missing declared fields** of the type, grouped by field
  kind: scalar, 0:1 reference, collection (ARRAY/LIST), map, enum.
  Already existing fields are not offered (a field exists exactly
  once).

- Submenu **missing declared annotations** (object level): declarations
  of the type including transient ones; pure wildcards (`doc:*`) cover the type
  itself. Free/tolerated annotations are a soft concept and are not offered in
  hard mode.

- The anonymous "new" does not exist: without a model type no new node.

### 4.2 0:1 parameter (reference field)

- Exactly **one** child allowed, of the declared type. An occupied 0:1 offers no
  add (open decision 3: alternatively an atomic replace action that removes
  the old child and sets the new one).

- If the field is an interface, the submenu offers the **concrete
  implementations**; the "approximately right" interface cast of the
  soft mode is dropped, the cast is set hard immediately.

- Enum field: no tree child, but a value selection (combo box of the literals).

### 4.3 Array / list

- The field node exists exactly once; "add" means "row with the element type".
  The field itself is not offered again, **rows any number of times** — the
  "existing excluded" rule applies only to the field, not to
  collection elements.

- With an interface element type: submenu of the concrete implementations
  (the same array-items case that the soft parser fixes up afterwards, here as
  an offer beforehand).

### 4.4 Map

- `mappingAllFields`: keys are free. "Add" offers a new entry; the key
  name is freely assignable (optional validation against the key type), the
  value comes from the mapping element type.

- Declared map: the submenu offers the declared keys.

### 4.5 Annotations

- Only declared annotations (including transient ones) are offerable.
  Field level: only the declarations that fit this field (explicit
  field declaration plus wildcard patterns, `*` mini-regex evaluated).

- The composite anchor is structurally as in the annotations concept
  (decision 7 there): under the field node the annotation is composite,
  on the object plain.

- Anonymous annotations ("some `@x`") are not offerable in hard mode.

### 4.6 Query layer

Between popup and `JsonModelDescriptor` a small query layer arises
(working title `permissibleChildren(node)` / `permissibleValues(node)`), which
per node kind delivers the permissible entries. The descriptor already knows
all of this (field map, collection type, contains hierarchy, wildcard
annotations); only the hard menu layer on top is missing. The same
layer feeds the enablement for paste/cut/delete/rename.

## 5. Sync rule (open)

- In hard mode every change parses immediately (`parseNow`), no queue, no
  timer. The calling edit returns only when the tree is fully parsed again.

- There is no visible "to be checked" state: the status palette
  is limited to OKAY (and ERROR as the result of an external break,
  see section 6). WARNING is a soft concept.

- **Prerequisite**: the parked HARD bug in
  `EditTree#notifyChildAdded` (comment "TODO hard parse") must be fixed first:
  the catch-all auto-typing of the tree runs ahead of the
  element-type propagation, so an added element ends as ERROR
  "does not match" instead of taking over the field's element type. Without
  this fix, every hard menu action is broken immediately.

## 6. Break rule and break dialog (open)

### 6.1 First defense: prevent

Breaking actions must not be executable in hard mode in the first
place (menu structure + enablement from `check()`). The dialog is the exception
safeguard, not the normal case.

### 6.2 The dialog

If an action passes the check although it is menu-reachable
(case not covered by the check, or the user insists on a structure
the model does not allow), this appears:

> **Title**: "Hard parse state"
> **Text**: "This action would break the hard parse state of the tree.
> Switch to soft parse?"
> **Buttons**: [Switch to soft]  [Cancel]

- **[Cancel]**: the action is **not executed** (resp. rolled back as one
  transaction); the tree stays valid-hard. Nothing happened.

- **[Switch to soft]**: the mode flips to SOFT_PARSE, the action is
  executed resp. stays; errors show as usual as
  WARNING/ERROR with the problems list.

The user can thus always abort — no state ever arises that they did not want.

### 6.4 Paste dry run: the parser as oracle (hard mode)

Paste is the action with the highest break risk because the stash is global
across all trees and can carry foreign content. Instead of a parallel
check logic, the parser itself is the oracle: the stash content is
cloned, the clone stays **in the air** (parent and tree reference
of the anchor, without docking, without notification) and is parsed synchronously against
the anchor. The binding paths decide as in the real tree —
field, element type, interface cast, annotation, wildcards —: the clone is
parsed as a whole subtree in pre-order (parents first), also nodes
that the propagation skips (explicit casts). Plus two cheap
pre-checks at seams that the air parse does not see: the
structure (node kind fits, 0:1 not double) and the root compatib-
ility of value objects to the anchor field (contains rule of the propa-
gation; cast-less means: the real paste adopts the field type).

- All OKAY -> the regular paste command docks; its synchronous
  parse confirms deterministically (idempotent), undo/redo/selection
  run as always. The clone was only the probe.

- Not OKAY -> break dialog (6.2) with the clone's first error message;
  cancel discards the probe without a trace — the tree was never touched,
  the hard state stayed green throughout.

This only works in hard mode, because only there parsing is synchronous
enough. In soft mode, paste stays blind and tolerant as before.

### 6.3 Check point: before or after execution

Recommendation: **check before execution.** The dialog appears before the
action touches the tree; only the answer decides whether it is executed or
discarded. Thus the after-case (state already broken, rollback
needed) is limited to two residual cases:

- **Model switch during the session** (descriptor reloaded, previously
  valid tree now invalid).

- **External break** (file reparse, git stand, foreign edit).

For these residual cases (open decision 1): the dialog offers the
switch; **cancel freezes hard mode** — all actions are gray until the
problems are fixed (then free again) or the user switches to soft after all. There is no
rollback here because no triggering edit exists.

### 6.5 The paste model at a glance

The stash is **global across all trees** — decisive is the
descriptor of the **target**, never that of the source. The model
relevance per candidate and target:

| Candidate -> target | Structure checks | Model must check |
|---|---|---|
| Property -> object | node kind | field declared, not yet present, structure kind fits |
| Annotation -> object/field | node kind | declared on the anchor, not yet present |
| Object row -> array field | node kind | cast contains-compatible with the element type |
| Object value -> 0:1 field | node kind | unoccupied, cast compatible |
| Row -> annotation | node kind | always ok (implicitly string) |

Division of labor of the checks (the answer to the selection dilemma):

- **Enablement (selection time):** only the cheap structure check
  (`canBeChildTo` world). Selection stays cheap, the menu is never
  wrong in a maintenance-heavy way.

- **Click:** the expensive oracle run (6.4) decides with the real
  parser over the whole clone, including depth.

- **Cut is move:** the same probe, the same decision; the
  ID reuse of the real paste command remains untouched.

### 6.6 Open points of the paste oracle

1. **Duplicates:** the probe does not check names — a second
   `comments` field or a second `@hint` on the same anchor parses green
   and would dock, although hard mode promises "field exists exactly
   once". Solution: extend the probe's structure pre-check with
   name duplicates at the anchor (cheap, on click). Until then,
   the hard state can contain a duplicate.

2. **Multi-select-copy lock:** `mixedNodeTypes` rejects annotation +
   field together. With the candidate check of the probe, the
   lock is no longer needed — copying a field together with its annotation is the
   most natural operation. Remove once 1. stands.

3. **Break dialog generally:** the oracle covers paste; the remaining
   actions (delete on mandatory fields, rename, external breaks) wait for
   step 3 of the implementation plan.

## 7. Value and name editing in hard mode (open)

- **Scalar values**: type-faithful immediate validation — LONG either parses or the
  input is rejected; BOOLEAN and enum are combo boxes, not free
  text fields. (Implemented: the panes write primitive values through as
  `SetNodeValueCommand` in BOTH modes — primitives are form-conformant,
  the parser evaluates the content; hard validates synchronously, soft follows
  asynchronously.)

- **Rename on fields**: in soft mode a rename is a kind change through the back door
  (new name -> different field -> different type moves along). In
  hard mode either forbidden (delete + correct add from the submenu)
  or as a hard re-type against the declaration with immediate conversion
  (open decision 2). Map keys stay freely assignable. (Implemented:
  forbid free text — the tree editor and the name row of the
  attributes pane refuse free text in hard mode with a fast-log note.
  The deliberate exception path is the candidate combo box: both the
  jsonField combo box of the attributes pane (fields of the parent description)
  and the name editor itself (tree editor and name row) offer
  in hard mode only the permissible names of the owner type —
  ALL declared fields (constructor params and fields, supertype chain included); a selection re-binds
  as a rename — the name is model-known, the parser evaluates the
  content. Transactional: the rename triggers the synchronous hard parse
  (notifyNodeNameChanged -> parseNow), an ERROR on the node
  or in the subtree rolls it back as undo — fast-log note and
  fast-log message window explain the refusal.)

- **Delete**: fields that the model declares mandatory (open
  decision 4: where does "not deletable" live in the model — required flag,
  non-null capability), are not deletable or only with a conscious
  "break the rule" confirmation that triggers the break dialog.
  Annotations die with their field (see annotations concept,
  decision 7) — uncritical, because the add path offers them again.

- **Paste/Cut**: only type-compatible candidates are admissible (including
  interface-contains check); `canPasteTo` and the enablement ask the
  query layer from section 4.6.

## 8. Open decisions

1. **External break**: dialog only with switch option; cancel freezes the
   hard mode (all actions gray) — or allows continuing with visible
   ERRORs? Recommendation: freeze.

2. **Rename on fields**: forbid or hard re-type against the
   declaration? Recommendation: forbid (smaller
   solution, no second typing path). Implemented: forbid for free text; the
   candidate combo boxes of the panes (permissible names of the owner type resp.
   jsonField fields of the parent description) are the deliberate
   exception path — a candidate selection also runs through as a
   rename in hard mode, the parser evaluates the content.

3. **0:1 replace**: no add on an occupied field or atomic
   replace action? Recommendation: first no add, replace later.

4. **Mandatory-field concept**: where does the model declare "not deletable"?
   (a required flag does not exist yet in `JsonFieldDescriptor` —
   to be added in the model concept if needed.)

5. **Undo in hard mode**: every undo level must likewise be valid-hard.
   Since commands are checked before execution, this is structurally
   given — to be verified once the sync rule stands.

6. **Hard menus also in the main menu** ("Edit" tab) or only in the tree popup?
   Recommendation: only popup, until the need arises.

## 9. Implementation plan

- **Step 0** (prerequisite): fix the HARD propagation bug in
  `EditTree#notifyChildAdded` — without it every hard action is broken immediately.

- **Step 1**: query layer `permissibleChildren` / `permissibleValues`
  on the `JsonModelDescriptor`.

- **Step 2**: popup submenus from the queries (section 4).

- **Step 3**: check-based enablement + break dialog (section 6).

- **Step 4**: value combos and type-faithful validation (section 7).

Apart from the implementation status in the table above, soft mode is the
supported mode; hard mode stays deliberately "TODO-marked" and not selectable until steps 0-4 are done.

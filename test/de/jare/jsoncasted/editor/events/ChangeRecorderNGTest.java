package de.jare.jsoncasted.editor.events;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.testng.annotations.Test;
import static org.testng.Assert.*;

import de.jare.debug.JsonDebugLevel;
import de.jare.jsoncasted.editor.command.RenameNodeCommand;
import de.jare.jsoncasted.editor.core.EditNodeProperty;
import de.jare.jsoncasted.editor.core.EditTree;
import de.jare.jsoncasted.editor.core.EditTreeWriter;
import de.jare.jsoncasted.editor.core.JsonTreeConverter;
import de.jare.jsoncasted.io.parserservice.JsonParserService;
import de.jare.jsoncasted.lang.JsonResource;

/**
 * Tests for the {@link ChangeRecorder} change model: recording of executed/undone/redone
 * commands, ring-buffer eviction, journal write/load roundtrip and same-tree replay.
 *
 * @author Janusch Rentenatus
 */
public class ChangeRecorderNGTest {

    private static EditTree importTree() throws Exception {
        final JsonResource resource = JsonParserService.parse("{ \"matrix\": 5 }", JsonDebugLevel.SIMPLE);
        assertNotNull(resource);
        return JsonTreeConverter.convertRessourceToEditTree(resource, "root");
    }

    private static EditNodeProperty matrixField(EditTree tree) {
        assertTrue(tree.getRoot().getChildAt(0) instanceof EditNodeProperty);
        return (EditNodeProperty) tree.getRoot().getChildAt(0);
    }

    /**
     * Execute, undo and redo are recorded with their change type, command class,
     * description and the affected node id.
     */
    @Test
    public void testRecordsExecuteUndoRedo() throws Exception {
        final EditTree tree = importTree();
        final EditNodeProperty matrix = matrixField(tree);
        final HistoryManager hm = new HistoryManager(tree);
        final ChangeRecorder recorder = new ChangeRecorder(hm);

        hm.execute(new RenameNodeCommand(matrix, "matrix99"));
        hm.undo();
        hm.redo();

        assertEquals(recorder.size(), 3, "execute + undo + redo are recorded");
        final List<ChangeRecorder.ChangeRecord> records = recorder.getRecords();
        assertEquals(records.get(0).changeType, "CMD_EXECUTED");
        assertEquals(records.get(1).changeType, "CMD_UNDONE");
        assertEquals(records.get(2).changeType, "CMD_REDONE");
        assertEquals(records.get(0).commandType, "RenameNodeCommand");
        assertTrue(records.get(0).description.contains("matrix99"), "description kept: " + records.get(0).description);
        assertEquals(records.get(0).action, "EXECUTE");
        assertEquals(records.get(1).action, "UNDO");
        assertEquals(records.get(0).affectedIds.length, 1, "the renamed node is the affected node");
        assertEquals(records.get(0).affectedIds[0], matrix.getEditId());
        assertTrue(records.get(0).timestamp > 0, "timestamp is set");
        recorder.detach();
    }

    /**
     * The ring buffer evicts the oldest record when the capacity is exceeded.
     */
    @Test
    public void testCapacityEvictsOldest() throws Exception {
        final EditTree tree = importTree();
        final EditNodeProperty matrix = matrixField(tree);
        final HistoryManager hm = new HistoryManager(tree);
        final ChangeRecorder recorder = new ChangeRecorder(hm, 2);

        hm.execute(new RenameNodeCommand(matrix, "a"));
        hm.execute(new RenameNodeCommand(matrix, "b"));
        hm.execute(new RenameNodeCommand(matrix, "c"));

        assertEquals(recorder.size(), 2, "capacity 2 keeps only the two newest records");
        final List<ChangeRecorder.ChangeRecord> records = recorder.getRecords();
        assertTrue(records.get(0).description.contains("\"b\"") || records.get(0).description.contains("b"),
                "oldest record evicted: " + records.get(0).description);
        assertTrue(records.get(1).description.contains("c"), "newest record kept: " + records.get(1).description);
        recorder.detach();
    }

    /**
     * The journal survives a write/load roundtrip with all metadata; loaded records have
     * no live command and are skipped by replay.
     */
    @Test
    public void testJournalWriteLoadRoundtrip() throws Exception {
        final EditTree tree = importTree();
        final EditNodeProperty matrix = matrixField(tree);
        final HistoryManager hm = new HistoryManager(tree);
        final ChangeRecorder recorder = new ChangeRecorder(hm);
        hm.execute(new RenameNodeCommand(matrix, "matrix99"));
        hm.undo();

        final Path journal = Files.createTempFile("change-journal", ".json");
        try {
            recorder.writeTo(journal);
            assertTrue(Files.size(journal) > 0, "journal file is written");

            final ChangeRecorder loaded = ChangeRecorder.load(journal, null);
            assertEquals(loaded.size(), 2, "both records are loaded");
            final List<ChangeRecorder.ChangeRecord> records = loaded.getRecords();
            assertEquals(records.get(0).changeType, "CMD_EXECUTED");
            assertEquals(records.get(1).changeType, "CMD_UNDONE");
            assertEquals(records.get(0).commandType, "RenameNodeCommand");
            assertTrue(records.get(0).description.contains("matrix99"));
            assertEquals(records.get(0).affectedIds[0], matrix.getEditId());
            assertEquals(loaded.replayOn(tree), 0, "loaded records carry no live command and are skipped");
            assertEquals(loaded.getLastReplaySkipped(), 2);
        } finally {
            Files.deleteIfExists(journal);
        }
        recorder.detach();
    }

    /**
     * Replay on the same tree re-applies the recorded CMD_EXECUTED commands: after undo the
     * rename is re-applied and the tree shows the renamed node again.
     */
    @Test
    public void testReplayOnSameTreeAfterUndo() throws Exception {
        final EditTree tree = importTree();
        final EditNodeProperty matrix = matrixField(tree);
        final HistoryManager hm = new HistoryManager(tree);
        final ChangeRecorder recorder = new ChangeRecorder(hm);

        hm.execute(new RenameNodeCommand(matrix, "matrix99"));
        assertTrue(EditTreeWriter.toJsonString(tree).contains("matrix99"));
        hm.undo();
        assertFalse(EditTreeWriter.toJsonString(tree).contains("matrix99"), "undone");

        final int applied = recorder.replayOn(tree);
        assertEquals(applied, 1, "the recorded execute is replayed");
        assertEquals(recorder.getLastReplaySkipped(), 1, "the recorded undo is not replayed");
        assertTrue(EditTreeWriter.toJsonString(tree).contains("matrix99"), "rename re-applied by replay");
        assertEquals(matrix.getName(), "matrix99");
        recorder.detach();
    }
}

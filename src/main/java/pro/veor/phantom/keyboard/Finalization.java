package pro.veor.phantom.keyboard;

/**
 * Main-owner-thread protocol for one dictation session. Dispatch backend events
 * to this owner. An event always carries the generation reserved at Start.
 * The decoder and recorder remain exclusively owned until their release is
 * acknowledged; a timeout must request cancellation, not start a second owner.
 * Neither audio nor transcript is retained by this controller.
 */
public final class Finalization {
    public enum Phase { IDLE, PREPARING, RECORDING, FINALIZING, DELIVERING, DRAINING }
    public enum Stage { NONE, DRAIN_AUDIO, DECODE_FINAL, POST_UI }
    public enum Outcome { NONE, PREPARATION_CANCELLED, CANCELLED, DELIVERED, EMPTY, STALE_EDITOR,
        WRITE_UNCONFIRMED, BACKEND_FAILED, TIMED_OUT }
    interface Editor {
        /** Same editor, connection, exact owned range and cursor as the recording. */
        boolean current();
        /** One verified final insertion. Must not send, retry or write outside owned range. */
        boolean insertVerified(String text);
    }

    private long generation, deadline, lastTime = -1;
    private Phase phase = Phase.IDLE;
    private Stage stage = Stage.NONE, terminalStage = Stage.NONE;
    private Outcome outcome = Outcome.NONE;
    private boolean released;

    Phase phase() { return phase; }
    Stage stage() { return stage; }
    Stage terminalStage() { return terminalStage; }
    Outcome outcome() { return outcome; }
    boolean canStart() { return phase == Phase.IDLE; }
    boolean needsDrain() { return phase == Phase.DRAINING; }

    private boolean owns(long id) { return id > 0 && id == generation; }
    private void time(long now) {
        if (now < 0 || now < lastTime) throw new IllegalArgumentException("Invalid monotonic time");
        lastTime = now;
    }

    long start(long now) {
        time(now);
        if (!canStart() || generation == Long.MAX_VALUE) return 0;
        generation++;
        phase = Phase.PREPARING;
        stage = terminalStage = Stage.NONE;
        outcome = Outcome.NONE;
        released = false;
        return generation;
    }

    boolean recording(long id) {
        if (!owns(id) || phase != Phase.PREPARING || released) return false;
        phase = Phase.RECORDING;
        return true;
    }

    boolean stop(long id, long now, long budget) {
        if (!owns(id) || (phase != Phase.PREPARING && phase != Phase.RECORDING)) return false;
        time(now);
        if (budget <= 0) throw new IllegalArgumentException("Nonpositive finalization budget");
        if (phase == Phase.PREPARING) retire(Outcome.PREPARATION_CANCELLED);
        else {
            phase = Phase.FINALIZING;
            stage = Stage.DRAIN_AUDIO;
            deadline = now > Long.MAX_VALUE - budget ? Long.MAX_VALUE : now + budget;
        }
        return true;
    }

    private void retire(Outcome why) {
        terminalStage = stage;
        outcome = why;
        stage = Stage.NONE;
        phase = released ? Phase.IDLE : Phase.DRAINING;
    }

    boolean expire(long id, long now) {
        if (!owns(id) || phase != Phase.FINALIZING) return false;
        time(now);
        if (now < deadline) return false;
        retire(Outcome.TIMED_OUT);
        return true;
    }

    boolean stage(long id, Stage next, long now) {
        if (!owns(id) || phase != Phase.FINALIZING) return false;
        if (next == null || next == Stage.NONE) throw new IllegalArgumentException("Missing stage");
        if (expire(id, now)) return false;
        // Final pieces may alternate drain and decode; once a UI callback is
        // queued, never accept an earlier stage from a delayed worker event.
        if (stage == Stage.POST_UI && next != Stage.POST_UI) return false;
        stage = next;
        return true;
    }

    boolean cancel(long id) {
        if (!owns(id) || (phase != Phase.PREPARING && phase != Phase.RECORDING && phase != Phase.FINALIZING))
            return false;
        retire(Outcome.CANCELLED);
        return true;
    }

    boolean backendFailed(long id) {
        if (!owns(id) || (phase != Phase.PREPARING && phase != Phase.RECORDING && phase != Phase.FINALIZING))
            return false;
        retire(Outcome.BACKEND_FAILED);
        return true;
    }

    boolean backendReleased(long id) {
        if (!owns(id) || phase == Phase.IDLE || released) return false;
        released = true;
        // Capture and decoder have both ended. Before Stop there is no
        // final callback to wait for and no watchdog to recover the UI.
        // After Stop a result may still be queued on the owner thread.
        if (phase == Phase.PREPARING || phase == Phase.RECORDING)
            retire(Outcome.BACKEND_FAILED);
        else if (phase == Phase.DRAINING) phase = Phase.IDLE;
        return true;
    }

    Outcome result(long id, String text, long now, Editor editor) {
        if (!owns(id) || phase != Phase.FINALIZING) return Outcome.NONE;
        if (expire(id, now)) return Outcome.TIMED_OUT;
        stage = Stage.POST_UI;
        if (text == null || text.isEmpty()) {
            retire(Outcome.EMPTY);
            return outcome;
        }
        // Claim delivery before calling the external editor. Even a re-entrant
        // or duplicate callback cannot commit again. There is intentionally no Send.
        phase = Phase.DELIVERING;
        Outcome result = Outcome.WRITE_UNCONFIRMED;
        try {
            if (editor == null || !editor.current()) result = Outcome.STALE_EDITOR;
            else if (editor.insertVerified(text) && editor.current()) result = Outcome.DELIVERED;
        } catch (RuntimeException | LinkageError ignored) {
            // The editor may have partially applied the write: never retry.
        } finally {
            retire(result);
        }
        return outcome;
    }
}

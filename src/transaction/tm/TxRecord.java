package transaction.tm;

import transaction.ResourceManager;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * In-memory state of one transaction at the coordinator.
 */
public class TxRecord {

    public enum State {
        ACTIVE, PREPARING, COMMITTED, ABORTED
    }

    public final int xid;

    public volatile State state = State.ACTIVE;

    /** Participant name to remote reference; the reference may be refreshed. */
    public final Map<String, ResourceManager> participants = new LinkedHashMap<>();

    /** True while phase two has not been acknowledged by every participant. */
    public boolean pending = false;

    /** True once the COMMIT/ABORT decision has been forced to the log. */
    public boolean decisionLogged = false;

    public TxRecord(int xid) {
        this.xid = xid;
    }
}
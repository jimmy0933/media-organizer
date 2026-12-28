package tw.mediaorganizer;

import java.util.List;

public class OperationState {
    public boolean isDeleting = false, undoing = false, operationHasSuccess = false, fileBusy = false;
    public int operationMoved = 0, operationFailed = 0, operationDeleted = 0, operationDeleteFailed = 0;
    public String destination = null;
    /** 這次移動或刪除的識別碼，讓分批授權的紀錄歸在同一次操作。 */
    public String operationId = "";
    public List<Scanner.Item> pendingDeletes = null;
    public List<MainActivity.MoveRecord> pending = null;
}

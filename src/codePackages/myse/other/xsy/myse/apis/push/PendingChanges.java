package other.xsy.myse.apis.push;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 单批次的待写入数据。新增行按单据 ID 和归一化行号去重，更新行保持原顺序。 */
public final class PendingChanges<T> {
    public final List<T> inserts = new ArrayList<>();
    public final List<T> updates = new ArrayList<>();
    public int buildFailures;
    private final Set<String> newPositions = new HashSet<>();

    public void add(T row, Long id) {
        if (id == null) {
            inserts.add(row);
        } else {
            updates.add(row);
        }
    }

    public boolean addLine(T row, Long id, Long parentId, Object position) {
        if (id == null && position != null && !newPositions.add(parentId + "#" + position)) {
            return false;
        }
        add(row, id);
        return true;
    }
}

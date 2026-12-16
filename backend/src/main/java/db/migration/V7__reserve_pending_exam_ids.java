package db.migration;

import java.sql.Connection;
import java.sql.SQLException;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** 보류 검사를 나중에 복원할 때 신규 검사나 반응의 번호와 충돌하지 않게 한다. */
public class V7__reserve_pending_exam_ids extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws SQLException {
        Connection connection = context.getConnection();
        boolean h2 = "H2".equals(connection.getMetaData().getDatabaseProductName());
        reserve(connection, h2, "exam", "exam_pending", "exam_id");
        reserve(connection, h2, "exam_coding", "exam_pending_coding", "coding_id");
        reserve(connection, h2, "ocr_job", "exam_pending_ocr", "ocr_id");
    }

    private void reserve(Connection connection, boolean h2, String active, String pending, String id)
            throws SQLException {
        try (var statement = connection.createStatement()) {
            long next;
            try (var rows = statement.executeQuery("select coalesce(max(" + id + "), 0) from " + pending)) {
                rows.next();
                next = Math.incrementExact(rows.getLong(1));
            }
            String clause = h2 ? " alter column " + id + " restart with " : " auto_increment = ";
            statement.execute("alter table " + active + clause + next);
        }
    }
}

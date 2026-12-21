package com.inchway.server.privacy;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 启动时把旧求助数据补齐为加密备注和粗化位置（SRS SEC-06）；幂等，可重复执行。
 */
@Component
public class PiiBackfill implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PiiBackfill.class);

    public record BackfillResult(int encryptedNotes, int coarsenedLocations) {
    }

    private record PlainNoteRow(long id, String note, String noteEnc) {
    }

    private final JdbcClient jdbc;
    private final PiiCipher cipher;
    private final Clock clock;

    public PiiBackfill(JdbcClient jdbc, PiiCipher cipher, Clock clock) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        BackfillResult r = backfill();
        if (r.encryptedNotes() > 0 || r.coarsenedLocations() > 0) {
            log.info("旧求助隐私补齐完成：加密备注 {} 条，粗化已结束求助位置 {} 条",
                    r.encryptedNotes(), r.coarsenedLocations());
        }
    }

    @Transactional
    public BackfillResult backfill() {
        List<PlainNoteRow> rows = jdbc.sql("SELECT id, note, note_enc FROM help_request WHERE note IS NOT NULL")
                .query((rs, i) -> new PlainNoteRow(rs.getLong("id"), rs.getString("note"), rs.getString("note_enc")))
                .list();
        for (PlainNoteRow r : rows) {
            String enc = r.noteEnc() != null ? r.noteEnc() : cipher.encrypt(r.note());
            jdbc.sql("UPDATE help_request SET note_enc = :enc, note = NULL WHERE id = :id")
                    .param("enc", enc).param("id", r.id())
                    .update();
        }
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        int coarsened = jdbc.sql("""
                        UPDATE help_request
                        SET geom = ST_SnapToGrid(geom, 0.002), coarsened_at = :now
                        WHERE status IN ('FINISHED', 'CANCELLED', 'ESCALATED')
                          AND coarsened_at IS NULL
                        """)
                .param("now", now)
                .update();
        return new BackfillResult(rows.size(), coarsened);
    }
}

package dev.delivery.controlplane.rollout;

import dev.delivery.controlplane.control.Command;
import dev.delivery.controlplane.control.CommandService.Conflict;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** CommandService holds the environment lock and publishes the result in this transaction. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class RolloutCommands {
    public static class InvalidPolicy extends RuntimeException {}

    private final JdbcTemplate db;

    public RolloutCommands(JdbcTemplate db) {
        this.db = db;
    }

    public UUID start(UUID env, Command.Start command, String actor) {
        if (!"guard-v1".equals(command.policy())) throw new InvalidPolicy();
        if (live(env) != null) throw new Conflict("ROLLOUT_ACTIVE");
        requireChange(db.update("""
                UPDATE flags SET mode='ROLLOUT', changed_at=clock_timestamp()
                WHERE env_id=? AND flag_key=? AND mode='OFF'
                """, env, command.flagKey()));
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO rollouts(id, env_id, flag_key, policy_version, state, stage, epoch,
                                     epoch_started_at, started_by, started_at)
                VALUES (?, ?, ?, ?, 'RUNNING', 0, 1, statement_timestamp(), ?, statement_timestamp())
                """, id, env, command.flagKey(), command.policy(), actor);
        return id;
    }

    private record Live(UUID id, String flag) {}

    private Live live(UUID env) {
        return db.query("""
                SELECT id, flag_key FROM rollouts
                WHERE env_id=? AND state IN ('RUNNING','PAUSED') FOR UPDATE
                """, rs -> rs.next() ? new Live(rs.getObject("id", UUID.class), rs.getString("flag_key")) : null, env);
    }

    private static void requireChange(int changed) {
        if (changed != 1) throw new Conflict("INVALID_TRANSITION");
    }

    public UUID change(UUID env, Command.ChangeRollout command) {
        Live live = live(env);
        if (live == null || !live.id().equals(command.rolloutId()) || !live.flag().equals(command.flagKey())) {
            throw new Conflict("INVALID_TRANSITION");
        }
        var flags = db.queryForList("""
                SELECT flag_key FROM flags WHERE env_id=? AND flag_key=? AND mode='ROLLOUT' FOR UPDATE
                """, String.class, env, live.flag());
        if (flags.isEmpty()) throw new Conflict("INVALID_TRANSITION");
        switch (command.op()) {
            case PAUSE -> requireChange(db.update("""
                    UPDATE rollouts SET state='PAUSED' WHERE id=? AND state='RUNNING'
                    """, live.id()));
            case RESUME -> requireChange(db.update("""
                    UPDATE rollouts SET state='RUNNING', epoch=epoch+1,
                        epoch_started_at=clock_timestamp(), next_window=0
                    WHERE id=? AND state='PAUSED'
                    """, live.id()));
            case ABORT -> turnOff(env, live.flag(), live.id());
            default -> throw new IllegalArgumentException("Unsupported rollout operation");
        }
        return live.id();
    }

    public UUID disable(UUID env, String flag) {
        Live live = live(env);
        UUID id = live != null && live.flag().equals(flag) ? live.id() : null;
        turnOff(env, flag, id);
        return id;
    }

    private void turnOff(UUID env, String flag, UUID id) {
        requireChange(db.update("""
                UPDATE flags SET mode='OFF', audience='{}', changed_at=clock_timestamp()
                WHERE env_id=? AND flag_key=? AND
                    CASE WHEN ? THEN mode='ROLLOUT' ELSE mode IN ('ON','TARGETED') END
                """, env, flag, id != null));
        if (id != null) {
            requireChange(db.update("""
                    UPDATE rollouts SET state='ABORTED', closed_at=clock_timestamp()
                    WHERE id=? AND state IN ('RUNNING','PAUSED')
                    """, id));
        }
    }
}

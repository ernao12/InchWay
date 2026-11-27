package com.inchway.server.obstacle;

import com.inchway.fusion.Reputation;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 上报者信誉（user_reputation）；没有记录的用户按新用户（α₀ = 3、β₀ = 2）处理。复核回写在 W3 复核模块里做。 */
@Repository
public class ReputationRepository {

    private final JdbcClient jdbc;

    public ReputationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Reputation find(long userId) {
        return jdbc.sql("SELECT alpha, beta FROM user_reputation WHERE user_id = :id")
                .param("id", userId)
                .query((rs, i) -> new Reputation(rs.getDouble("alpha"), rs.getDouble("beta")))
                .optional()
                .orElseGet(Reputation::newUser);
    }
}

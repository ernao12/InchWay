package com.inchway.server.demo;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.inchway.server.user.OrgEntity;
import com.inchway.server.user.OrgMapper;
import com.inchway.server.user.Role;
import com.inchway.server.user.UserService;
import com.inchway.server.volunteer.VolunteerService;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 演示账号（规划 §5.7：每个角色一个，处置单位、志愿者、公众各两个）。
 *
 * <p>只有配置了 {@code DEMO_PASSWORD} 才创建，所有演示账号共用这个密码；密码不写进代码和迁移脚本，
 * 生产环境不配置这个变量就不会有演示账号。已存在的账号不改动。
 */
@Component
public class DemoAccountSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoAccountSeeder.class);

    private final UserService users;
    private final OrgMapper orgs;
    private final VolunteerService volunteers;
    private final Clock clock;
    private final String password;

    public DemoAccountSeeder(UserService users, OrgMapper orgs, VolunteerService volunteers, Clock clock,
                             @Value("${inchway.demo.password:}") String password) {
        this.users = users;
        this.orgs = orgs;
        this.volunteers = volunteers;
        this.clock = clock;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (password == null || password.isBlank()) {
            log.info("未配置 DEMO_PASSWORD，跳过演示账号");
            return;
        }
        long city = ensureOrg("演示市政处置中心", "MUNICIPAL");
        long estate = ensureOrg("演示物业公司", "PROPERTY");

        int created = 0;
        created += ensureUser("admin", "超级管理员", Role.SUPER_ADMIN, null);
        created += ensureUser("operator", "平台运营", Role.OPERATOR, null);
        created += ensureUser("reviewer", "审核员", Role.REVIEWER, null);
        created += ensureUser("handler-city", "市政处置员", Role.ORG_HANDLER, city);
        created += ensureUser("handler-estate", "物业刘经理", Role.ORG_HANDLER, estate);
        created += ensureUser("volunteer1", "志愿者小周", Role.VOLUNTEER, null);
        created += ensureUser("volunteer2", "志愿者小赵", Role.VOLUNTEER, null);
        created += ensureUser("public1", "小李", Role.PUBLIC, null);
        created += ensureUser("public2", "王女士", Role.PUBLIC, null);
        created += ensureUser("assisted1", "林阿姨", Role.ASSISTED, null);
        // 演示志愿者视为已通过审核（V10 的补录只覆盖迁移时已存在的账号）
        for (String name : new String[] {"volunteer1", "volunteer2"}) {
            users.findByUsername(name).ifPresent(u -> {
                if (volunteers.myApplication(u.getId()).isEmpty()) {
                    volunteers.ensureApproved(u.getId(), null);
                }
            });
        }
        log.info("演示账号就绪，本次新建 {} 个", created);
    }

    private long ensureOrg(String name, String type) {
        OrgEntity existing = orgs.selectOne(Wrappers.<OrgEntity>lambdaQuery().eq(OrgEntity::getName, name));
        if (existing != null) {
            return existing.getId();
        }
        OrgEntity o = new OrgEntity();
        o.setName(name);
        o.setOrgType(type);
        o.setCreatedAt(OffsetDateTime.now(clock));
        orgs.insert(o);
        return o.getId();
    }

    private int ensureUser(String username, String displayName, Role role, Long orgId) {
        if (users.findByUsername(username).isPresent()) {
            return 0;
        }
        users.create(username, password, displayName, role, orgId);
        return 1;
    }
}

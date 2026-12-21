package com.inchway.server.privacy;

import cn.dev33.satoken.stp.StpUtil;
import com.inchway.common.api.ApiResponse;
import com.inchway.server.privacy.ConsentDtos.ConsentView;
import com.inchway.server.privacy.ConsentDtos.GrantRequest;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 敏感个人信息单独同意的查询、授权与撤回接口（SRS SEC-05）。 */
@RestController
@RequestMapping("/api/v1/me/consents")
@Tag(name = "隐私与授权", description = "敏感个人信息的单独同意查询、授权与撤回")
public class ConsentController {

    private final ConsentService consents;

    public ConsentController(ConsentService consents) {
        this.consents = consents;
    }

    @GetMapping
    @Operation(summary = "查询我的单独同意状态",
            description = "返回 HELP（求助与位置共享）、PROFILE（残障状况与出行画像）两项的授权状态与说明文字")
    public ApiResponse<List<ConsentView>> list() {
        return ApiResponse.ok(consents.list(StpUtil.getLoginIdAsLong()), TraceIdFilter.current());
    }

    @PutMapping("/{scope}")
    @Operation(summary = "授予单独同意",
            description = "提交当前同意文本版本号（v1）；版本不匹配返回 400，可重复调用并记审计日志")
    public ApiResponse<ConsentView> grant(
            @Parameter(description = "授权范围：HELP 或 PROFILE") @PathVariable ConsentScope scope,
            @Valid @RequestBody GrantRequest request,
            HttpServletRequest http) {
        return ApiResponse.ok(
                consents.grant(StpUtil.getLoginIdAsLong(), scope, request.policyVersion(), http.getRemoteAddr()),
                TraceIdFilter.current());
    }

    @DeleteMapping("/{scope}")
    @Operation(summary = "撤回单独同意",
            description = "本来未同意时原样返回；撤回 HELP 时若有进行中的求助返回 409，否则抹去历史求助备注、粗化位置并将在线志愿者下线")
    public ApiResponse<ConsentView> revoke(
            @Parameter(description = "授权范围：HELP 或 PROFILE") @PathVariable ConsentScope scope,
            HttpServletRequest http) {
        return ApiResponse.ok(
                consents.revoke(StpUtil.getLoginIdAsLong(), scope, http.getRemoteAddr()),
                TraceIdFilter.current());
    }
}

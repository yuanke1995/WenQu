package com.wenqu.ai.service.useradmin;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.UserPageQuery;
import com.wenqu.ai.service.org.OrgService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.user.MemberOverviewVo;
import com.wenqu.ai.vo.user.UserPageVo;
import com.wenqu.ai.vo.user.UserPreferenceVo;
import com.wenqu.ai.vo.user.UserRowVo;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

/**
 * 用户查询与导出：列表、成员概览、分页查询、CSV 导出、个人偏好读取。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class UserQueryService {

    private final OrgService orgService;

    public ResultJson<List<UserRowVo>> list() {
        return ResultJson.ok(orgService.listUsersWithRoles());
    }

    public ResultJson<MemberOverviewVo> overview() {
        return ResultJson.ok(orgService.memberOverview());
    }

    public ResultJson<UserPageVo> page(UserPageQuery q) {
        UserPageQuery query = q == null ? new UserPageQuery() : q;
        OrgService.MemberFilter f = new OrgService.MemberFilter(query.getKw(), query.getDepartmentId(),
                query.getStatus(), query.getLocked(), query.getMinFail(), query.getInactiveDays(),
                query.getLoggedInToday(), query.getAuthSource(), query.getRoleSource(),
                Boolean.TRUE.equals(query.getUnassigned()),
                query.getPage() == null ? 1 : query.getPage(), query.getSize() == null ? 20 : query.getSize());
        return ResultJson.ok(orgService.pageUsers(f));
    }

    public void export(UserPageQuery q, HttpServletResponse response) throws IOException {
        UserPageQuery query = q == null ? new UserPageQuery() : q;
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition",
                "attachment; filename=\"wenqu-members-" + LocalDate.now() + ".csv\"");
        Writer w = new OutputStreamWriter(response.getOutputStream(), StandardCharsets.UTF_8);
        orgService.exportMembersCsv(new OrgService.MemberFilter(query.getKw(), query.getDepartmentId(),
                query.getStatus(), query.getLocked(), query.getMinFail(), query.getInactiveDays(),
                query.getLoggedInToday(), query.getAuthSource(), query.getRoleSource(),
                Boolean.TRUE.equals(query.getUnassigned()), 1, 1), w);
        w.flush();
    }

    public ResultJson<UserPreferenceVo> preference() {
        return ResultJson.ok(orgService.getPreference(RequestUser.uid(), RequestUser.role()));
    }
}

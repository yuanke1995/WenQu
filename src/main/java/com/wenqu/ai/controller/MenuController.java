package com.wenqu.ai.controller;

import com.wenqu.ai.dto.MenuLayoutRequest;
import com.wenqu.ai.dto.MenuSaveRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.menuapi.MenuWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 菜单管理接口（权限管理页）：侧边栏菜单数据源的增删改查。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；逻辑在 service.menuapi.MenuWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/menu")
@RequiredArgsConstructor
@Tag(name = "菜单管理", description = "侧边栏菜单数据源（RBAC 按角色绑定下发）")
public class MenuController {

    private final MenuWebService webService;

    @Operation(summary = "菜单列表", description = "全量平铺（含隐藏），按 sortOrder 升序；前端组树")
    @Permission("menu:read")
    @GetMapping("/list")
    public ResultJson<List<Map<String, Object>>> list() {
        return webService.list();
    }

    @Operation(summary = "新建菜单",
            description = "body: parentId(可选)/name(必填)/icon/path/sortOrder/visible(1显0隐)"
                    + "/renderAs(sidebar|tab|group|hidden)。"
                    + "tab 型必须指定父菜单；group 型不可配路径")
    @Permission("menu:manage")
    @PostMapping
    public ResultJson<Map<String, Object>> create(@RequestBody MenuSaveRequest body) {
        return webService.create(body);
    }

    @Operation(summary = "编辑菜单", description = "仅更新 body 中出现的字段；父级变更做环检测；renderAs 组合校验在合并后的最终态上做")
    @Permission("menu:manage")
    @PutMapping("/{id}")
    public ResultJson<Map<String, Object>> update(@PathVariable("id") String id, @RequestBody MenuSaveRequest body) {
        return webService.update(id, body);
    }

    @Operation(summary = "删除菜单", description = "内置菜单与含子菜单的不可删；级联清理角色绑定")
    @Permission("menu:manage")
    @DeleteMapping("/{id}")
    public ResultJson<Void> delete(@Parameter(description = "菜单 ID") @PathVariable("id") String id) {
        return webService.delete(id);
    }

    @Operation(summary = "我的侧栏布局读取",
            description = "返回 {customized, order:[menuId…], hidden:[menuId…], menus:[侧栏可调项全集]}。"
                    + "customized=false 表示走菜单表默认；menus 是**未施加个人偏好**的 sidebar/group 顶级项"
                    + "（含已被自己隐藏的），抽屉据此渲染开关行——侧栏实际渲染的 /auth/me menus 里没有隐藏项")
    @Permission("self:preference")
    @GetMapping("/my-layout")
    public ResultJson<Map<String, Object>> myLayout() {
        return webService.myLayout();
    }

    @Operation(summary = "我的侧栏布局保存",
            description = "body: { order:[menuId…], hidden:[menuId…], reset?:true }。"
                    + "只接受本人有权看到的菜单（越权/已删除的 id 静默丢弃）；"
                    + "reset=true 恢复默认顺序与全部显示。纯个人偏好，不改变其他人侧栏")
    @Permission("self:preference")
    @PutMapping("/my-layout")
    public ResultJson<Map<String, Object>> saveMyLayout(@RequestBody MenuLayoutRequest body) {
        return webService.saveMyLayout(body);
    }
}

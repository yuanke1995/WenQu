package com.wenqu.ai.service.menuapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.MenuLayoutRequest;
import com.wenqu.ai.dto.MenuSaveRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.Menu;
import com.wenqu.ai.model.User;
import com.wenqu.ai.service.org.MenuService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 菜单管理与个人侧栏布局编排。 */
@Service
@RequiredArgsConstructor
public class MenuWebService {

    private final MenuService menuService;
    private final UserMapper userMapper;

    public ResultJson list() {
        return ResultJson.ok(menuService.list());
    }

    public ResultJson create(MenuSaveRequest body) {
        MenuSaveRequest b = body == null ? new MenuSaveRequest() : body;
        Menu m = menuService.create(new MenuService.MenuFields(str(b.getParentId()), str(b.getName()),
                str(b.getIcon()), str(b.getPath()), intOrNull(b.getSortOrder(), "sortOrder"),
                intOrNull(b.getVisible(), "visible"), str(b.getRenderAs())));
        return ResultJson.ok(m, "已创建");
    }

    public ResultJson update(String id, MenuSaveRequest body) {
        MenuSaveRequest b = body == null ? new MenuSaveRequest() : body;
        menuService.update(id, new MenuService.MenuFields(str(b.getParentId()), str(b.getName()),
                str(b.getIcon()), str(b.getPath()), intOrNull(b.getSortOrder(), "sortOrder"),
                intOrNull(b.getVisible(), "visible"), str(b.getRenderAs())));
        return ResultJson.ok("已保存");
    }

    public ResultJson delete(String id) {
        menuService.delete(id);
        return ResultJson.ok("已删除");
    }

    public ResultJson myLayout() {
        User u = userMapper.selectById(RequestUser.uid());
        String prefJson = u == null ? null : u.getMenuPref();
        MenuService.MenuPref p = menuService.parsePref(prefJson);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("customized", p != null);
        out.put("menus", menuService.adjustableSidebarMenus(RequestUser.uid()));
        out.put("order", p == null ? List.of() : p.order);
        out.put("hidden", p == null ? List.of() : p.hidden);
        return ResultJson.ok(out);
    }

    public ResultJson saveMyLayout(MenuLayoutRequest body) {
        MenuLayoutRequest b = body == null ? new MenuLayoutRequest() : body;
        menuService.saveMyPref(RequestUser.uid(), strList(b.getOrder()),
                strList(b.getHidden()), Boolean.TRUE.equals(b.getReset()));
        return ResultJson.ok("已保存");
    }

    private static String str(Object v) {
        if (v == null){ return null; }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static Integer intOrNull(Object v, String field) {
        if (v == null || String.valueOf(v).isBlank()){ return null; }
        try {
            return Integer.valueOf(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new BizException("字段 " + field + " 须为整数");
        }
    }

    private static List<String> strList(Object v) {
        if (!(v instanceof List<?> list)){ return null; }
        List<String> out = new ArrayList<>();
        for (Object o : list) {
            String s = o == null ? null : String.valueOf(o).trim();
            if (s != null && !s.isEmpty()){ out.add(s); }
        }
        return out;
    }
}

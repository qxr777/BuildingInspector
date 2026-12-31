package edu.whut.cs.bi.api.controller;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.exception.ServiceException;
import edu.whut.cs.bi.api.service.AppTaskService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.shiro.authz.AuthorizationException;
import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v2/task")
public class ApiTaskV2Controller {
    private final AppTaskService tasks;

    @PostMapping
    @RequiresPermissions("biz:project:edit")
    public AjaxResult create(@RequestBody(required = false) AppTaskService.CreateRequest request) {
        return AjaxResult.success("新增成功", tasks.create(request));
    }

    @PostMapping("/batch")
    @RequiresPermissions("biz:project:edit")
    public AjaxResult createBatch(@RequestBody(required = false) AppTaskService.BatchCreateRequest request) {
        return AjaxResult.success("新增成功", tasks.createBatch(request));
    }

    @ExceptionHandler(ServiceException.class)
    public AjaxResult businessError(ServiceException ex) {
        return AjaxResult.error(ex.getMessage());
    }

    @ExceptionHandler(AuthorizationException.class)
    public AjaxResult forbidden() {
        return AjaxResult.error("没有操作权限");
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public AjaxResult invalidRequest() {
        return AjaxResult.error("请求参数格式不正确");
    }

    @ExceptionHandler(Exception.class)
    public AjaxResult failed(Exception ex) {
        log.error("App 新建检测任务失败", ex);
        return AjaxResult.error("桥梁管理操作失败，请稍后重试");
    }
}

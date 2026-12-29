package edu.whut.cs.bi.api.controller;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.exception.ServiceException;
import edu.whut.cs.bi.api.service.AppBridgeCardService;
import edu.whut.cs.bi.api.service.AppBuildingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.shiro.authz.AuthorizationException;
import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v2/building")
public class ApiControllerV2 {
    private final AppBuildingService buildings;
    private final AppBridgeCardService cards;

    @GetMapping("/templates")
    @RequiresPermissions("biz:building:add")
    public AjaxResult templates() {
        return AjaxResult.success("查询成功", buildings.templates());
    }

    @GetMapping("/areas")
    @RequiresPermissions("biz:building:list")
    public AjaxResult areas() {
        return AjaxResult.success("查询成功", buildings.areas());
    }

    @GetMapping("/lines")
    @RequiresPermissions("biz:building:list")
    public AjaxResult lines() {
        return AjaxResult.success("查询成功", buildings.lines());
    }

    @GetMapping("/listByLine")
    @RequiresPermissions("biz:building:list")
    public AjaxResult listByLine(@RequestParam(value = "line", required = false) String line,
                                 @RequestParam(value = "exact", defaultValue = "false") boolean exact) {
        return AjaxResult.success("查询成功", buildings.listByLine(line, exact));
    }

    @PostMapping
    @RequiresPermissions("biz:building:add")
    public AjaxResult create(@RequestBody(required = false) AppBuildingService.CreateRequest request) {
        return AjaxResult.success("新增成功", buildings.create(request));
    }

    @PostMapping("/{bid}/children")
    @RequiresPermissions("biz:building:add")
    public AjaxResult appendChildren(@PathVariable("bid") Long bid,
                                     @RequestBody(required = false) AppBuildingService.AppendRequest request) {
        return AjaxResult.success("追加成功", buildings.appendChildren(bid, request));
    }

    @PostMapping("/{bid}/children/update")
    @RequiresPermissions("biz:building:add")
    public AjaxResult renameChildren(@PathVariable("bid") Long bid,
                                     @RequestBody(required = false) AppBuildingService.RenameRequest request) {
        buildings.renameChildren(bid, request);
        return AjaxResult.success("修改成功");
    }

    @GetMapping({"/{bid}/deleteCheck", "/deleteCheck"})
    @RequiresPermissions("biz:building:remove")
    public AjaxResult deleteCheck(@PathVariable(value = "bid", required = false) Long bid) {
        return AjaxResult.success("查询成功", buildings.deleteCheck(bid));
    }

    @PostMapping({"/{bid}/delete", "/delete"})
    @RequiresPermissions("biz:building:remove")
    public AjaxResult delete(@PathVariable(value = "bid", required = false) Long bid) {
        buildings.delete(bid);
        return AjaxResult.success("删除成功");
    }

    @GetMapping("/{bid}/property")
    @RequiresPermissions("biz:building:view")
    public AjaxResult getProperty(@PathVariable("bid") Long bid) {
        return AjaxResult.success("查询成功", cards.get(bid));
    }

    @PostMapping("/{bid}/property/create")
    @RequiresPermissions("biz:property:edit")
    public AjaxResult createProperty(@PathVariable("bid") Long bid) {
        return AjaxResult.success("创建成功", cards.create(bid));
    }

    @PostMapping("/{bid}/property")
    @RequiresPermissions("biz:property:edit")
    public AjaxResult saveProperty(@PathVariable("bid") Long bid, @RequestBody List<AppBridgeCardService.Edit> edits) {
        return AjaxResult.success("保存成功", cards.save(bid, edits));
    }

    @GetMapping("/{bid}/cardPhoto")
    @RequiresPermissions("biz:building:view")
    public AjaxResult photos(@PathVariable("bid") Long bid) {
        return AjaxResult.success("查询成功", cards.images(bid));
    }

    @PostMapping("/{bid}/cardPhoto")
    @RequiresPermissions("biz:property:edit")
    public AjaxResult upload(@PathVariable("bid") Long bid,
                             @RequestParam(value = "kind", required = false) String kind,
                             @RequestParam(value = "index", defaultValue = "0") String index,
                             @RequestParam(value = "file", required = false) MultipartFile file) {
        return AjaxResult.success("上传成功", cards.upload(bid, kind, index, file));
    }

    @PostMapping("/{bid}/cardPhoto/delete")
    @RequiresPermissions("biz:property:edit")
    public AjaxResult deletePhoto(@PathVariable("bid") Long bid,
                                  @RequestParam(value = "kind", required = false) String kind,
                                  @RequestParam(value = "index", defaultValue = "0") String index) {
        cards.deletePhoto(bid, kind, index);
        return AjaxResult.success("删除成功");
    }

    // App 不一定发送 X-Requested-With，业务失败始终返回 JSON。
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
        log.error("App 桥梁管理操作失败", ex);
        return AjaxResult.error("桥梁管理操作失败，请稍后重试");
    }
}

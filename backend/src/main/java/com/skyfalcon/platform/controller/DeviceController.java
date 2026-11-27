package com.skyfalcon.platform.controller;

import com.skyfalcon.platform.model.DeviceDetailView;
import com.skyfalcon.platform.model.DeviceSnapshot;
import com.skyfalcon.platform.model.DeviceStatusSnapshot;
import com.skyfalcon.platform.model.DeviceTreeNode;
import com.skyfalcon.platform.model.OsdChangePage;
import com.skyfalcon.platform.model.OsdSnapshotView;
import com.skyfalcon.platform.service.DeviceEventStream;
import com.skyfalcon.platform.service.DeviceSdkService;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 设备管理接口：拓扑树、设备详情、机场/飞机状态快照、OSD 遥测与变更记录、SSE 事件流。
 */
@RestController
@RequestMapping("/api/devices")
public class DeviceController {

    private final DeviceSdkService deviceSdkService;
    private final DeviceEventStream eventStream;

    public DeviceController(DeviceSdkService deviceSdkService, DeviceEventStream eventStream) {
        this.deviceSdkService = deviceSdkService;
        this.eventStream = eventStream;
    }

    @GetMapping("/tree")
    public List<DeviceTreeNode> tree() {
        return deviceSdkService.topology();
    }

    @GetMapping
    public List<DeviceSnapshot> devices() {
        return deviceSdkService.snapshots();
    }

    @GetMapping("/snapshots/docks")
    public List<DeviceStatusSnapshot> dockSnapshots() {
        return deviceSdkService.dockSnapshots();
    }

    @GetMapping("/snapshots/drones")
    public List<DeviceStatusSnapshot> droneSnapshots() {
        return deviceSdkService.droneSnapshots();
    }

    @GetMapping("/{sn}")
    public DeviceDetailView detail(@PathVariable String sn) {
        return deviceSdkService.detail(sn);
    }

    @GetMapping("/{sn}/osd")
    public OsdSnapshotView osd(@PathVariable String sn) {
        return deviceSdkService.osd(sn);
    }

    @GetMapping("/{sn}/osd/changes")
    public OsdChangePage changes(@PathVariable String sn,
                                 @RequestParam(defaultValue = "0") long since,
                                 @RequestParam(defaultValue = "200") int limit) {
        return deviceSdkService.osdChanges(sn, since, limit);
    }

    /** 设备与 OSD 变更推送：事件名 device / osd / topo-change / device-change / ping。 */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        return eventStream.subscribe();
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> notFound(NoSuchElementException error) {
        return ResponseEntity.status(404).body(Map.of("error", error.getMessage()));
    }
}

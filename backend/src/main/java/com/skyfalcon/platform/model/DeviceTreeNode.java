package com.skyfalcon.platform.model;

import java.util.List;

/**
 * 设备拓扑树节点：机场为根，挂载其下飞机与负载。
 */
public record DeviceTreeNode(
        String sn,
        String name,
        String deviceName,
        String modelKey,
        String modelName,
        String deviceClass,
        String parentSn,
        boolean online,
        List<DeviceTreeNode> children
) {
}

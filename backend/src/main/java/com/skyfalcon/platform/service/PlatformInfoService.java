package com.skyfalcon.platform.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.stereotype.Service;

/**
 * 启动时从候选词中随机生成平台名称，保证同一进程内名称稳定。
 */
@Service
public class PlatformInfoService {

    private static final String[][] BRANDS = {
            {"云隼", "SkyFalcon"},
            {"星巡", "StarPatrol"},
            {"天穹", "SkyVault"},
            {"玄鸟", "XuanBird"},
            {"长风", "LongWind"},
            {"极目", "HorizonEye"},
            {"苍穹", "AzureSky"},
            {"凌空", "SkyLeap"},
            {"翔龙", "SoaringDragon"},
            {"鹰眼", "EagleEye"}
    };

    private static final String[] SLOGANS = {
            "让每一次起飞都有迹可循",
            "连接天空与数据的桥梁",
            "低空运营一体化管理中枢",
            "看得见、管得住、调得动",
            "从航线规划到任务闭环"
    };

    private final String shortName;
    private final String name;
    private final String nameEn;
    private final String slogan;

    public PlatformInfoService() {
        int index = ThreadLocalRandom.current().nextInt(BRANDS.length);
        this.shortName = BRANDS[index][0] + " " + BRANDS[index][1];
        this.name = this.shortName + " 无人机管理平台";
        this.nameEn = BRANDS[index][1] + " Drone Operations Platform";
        this.slogan = SLOGANS[ThreadLocalRandom.current().nextInt(SLOGANS.length)];
    }

    public Map<String, Object> describe() {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", name);
        info.put("shortName", shortName);
        info.put("nameEn", nameEn);
        info.put("slogan", slogan);
        return info;
    }
}

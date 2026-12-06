package com.example.medremind.domain;

/**
 * 系统自动记录服药事实时使用的固定 actor。
 *
 * medication_records.actor_id 是 NOT NULL 且外键指向 users(id)，
 * 因此不能写 NULL、也不能借用真实用户（冒名且注销时会被连带删除）。
 * 这个账号在 V33 迁移里创建为 DISABLED，不参与登录与通知收件人。
 */
public final class SystemActor {

    public static final String USER_ID = "00000000-0000-0000-0000-000000000001";
    public static final String USERNAME = "system.medication-bot";
    public static final String ACTOR_ROLE = "SYSTEM";
    public static final String DISPLAY_NAME = "系统自动记录";

    private SystemActor() { }
}

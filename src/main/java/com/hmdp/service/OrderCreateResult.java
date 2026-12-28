package com.hmdp.service;

/** 已确定的落库结果。数据库连接故障和事务异常继续抛出，保留预扣凭证重试。 */
public enum OrderCreateResult {
    SUCCESS, ALREADY_EXISTS, DUPLICATE_ORDER, OUT_OF_STOCK, VOUCHER_NOT_FOUND
}

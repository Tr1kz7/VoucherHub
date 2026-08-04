package com.hmdp.utils;

/*
* 分布式锁
* */
public interface ILock {
    /**
     * 尝试获取锁
     * @param timeoutSec 锁的持有时间，过期自动释放
     * @return true代表成功，false代表失败
     * */
    boolean tryLock(long timeoutSec);

    /**
     * 释放锁
     * */
    void unlock();
}

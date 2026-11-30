package com.fairdrop.registration.readiness;

import java.util.List;
public interface DrawReadinessContributor {
    /** 冻结事务里只读，不加锁；返回给管理员的未通过原因。 */
    List<String> check(long dropId);
}

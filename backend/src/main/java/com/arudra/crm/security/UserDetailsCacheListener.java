package com.arudra.crm.security;

import jakarta.persistence.PostPersist;
import jakarta.persistence.PostRemove;
import jakarta.persistence.PostUpdate;

/** JPA entity listener on User and Role: any change drops the cached sign-in details. */
public class UserDetailsCacheListener {
    @PostPersist @PostUpdate @PostRemove
    void changed(Object entity) {
        UserDetailsCache.evictAll();
    }
}

package com.crypto.api.service;

import com.crypto.api.entity.AlertNotificationDelivery;
import com.crypto.api.entity.User;
import com.crypto.api.repository.UserMapper;
import org.springframework.stereotype.Component;

import java.util.Objects;

@Component
class AlertNotificationRecipientAccess {

    static final String RECIPIENT_SCOPE_CHANGED = "RECIPIENT_SCOPE_CHANGED";

    private final UserMapper users;

    AlertNotificationRecipientAccess(UserMapper users) {
        this.users = users;
    }

    boolean allows(AlertNotificationDelivery delivery) {
        Long tenantId = delivery.getTenantId();
        Long userId = delivery.getUserId();
        if (tenantId == null || tenantId <= 0) {
            return false;
        }
        boolean broadcast = AlertNotificationDelivery.TYPE_ALERT_EVENT.equals(delivery.getNotificationType());
        if (userId == null || userId <= 0) {
            return broadcast && userId == null;
        }
        User user = users.selectById(userId);
        return isEligible(user, tenantId)
                && (broadcast || Objects.equals(delivery.getUsername(), user.getUsername()));
    }

    static boolean isEligible(User user, Long tenantId) {
        return user != null && Integer.valueOf(1).equals(user.getStatus())
                && Objects.equals(tenantId, user.getTenantId())
                && user.getUsername() != null && !user.getUsername().isBlank();
    }
}

package com._42195km.msa.userrecapservice.application.service.client;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** user-service에서 한 묶음 사용자의 수신 이메일을 일괄 조회하는 포트 */
public interface UserEmailClient {

	Map<UUID, String> findEmailsByUserIds(Collection<UUID> userIds);
}

package com._42195km.msa.user.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com._42195km.msa.user.infrastructure.persistence.UserJpaRepository.UserEmailProjection;

class UserRepositoryEmailTest {

	@Test
	@DisplayName("빈 목록이면 DB 조회 없이 빈 맵을 반환한다")
	void returnsEmptyMapForNullOrEmptyInput() {
		UserJpaRepository jpaRepository = mock(UserJpaRepository.class);
		UserRepositoryImpl repository = new UserRepositoryImpl(jpaRepository);

		assertThat(repository.findEmailsByUserIds(null)).isEmpty();
		assertThat(repository.findEmailsByUserIds(List.of())).isEmpty();
		verifyNoInteractions(jpaRepository);
	}

	@Test
	@DisplayName("미탈퇴(isDeleted=false) 조회 결과에서 공백·null 이메일을 거르고 userId -> email 맵을 만든다")
	void mapsValidEmailsAndFiltersBlankValues() {
		UserJpaRepository jpaRepository = mock(UserJpaRepository.class);
		UserRepositoryImpl repository = new UserRepositoryImpl(jpaRepository);

		UUID u1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
		UUID u2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
		UUID u3 = UUID.fromString("00000000-0000-0000-0000-000000000003");
		List<UUID> ids = List.of(u1, u2, u3);

		UserEmailProjection p1 = projection(u1, "runner1@example.com");
		UserEmailProjection p2 = projection(u2, "  ");
		UserEmailProjection p3 = projection(u3, null);
		when(jpaRepository.findEmailsByIdInAndIsDeletedIsFalse(ids)).thenReturn(List.of(p1, p2, p3));

		Map<UUID, String> result = repository.findEmailsByUserIds(ids);

		assertThat(result).containsExactlyEntriesOf(Map.of(u1, "runner1@example.com"));
		verify(jpaRepository).findEmailsByIdInAndIsDeletedIsFalse(ids);
	}

	private static UserEmailProjection projection(UUID id, String email) {
		return new UserEmailProjection() {
			@Override
			public UUID getId() {
				return id;
			}

			@Override
			public String getEmail() {
				return email;
			}
		};
	}
}

package com._42195km.msa.userrecapservice.domain.model;

import java.time.LocalDateTime;
import java.util.UUID;

import org.springframework.data.domain.Persistable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 메일로 나간 리캡 고정 열람 링크의 토큰 해시 매핑.
 *
 * <p>원문 토큰이 아니라 SHA-256 해시(64자 hex)를 PK로 두고, target_month와 user_id를 함께 저장해
 * 링크 클릭 시 추가 조인이나 쓰기 없이 단건 읽기만으로 S3 키({@link RecapFileKey})를 계산한다.
 * 발송 재시도 시 새 토큰이 발급될 수 있어 {@link RecapDeliveryOutbox}와 1:N 관계다.</p>
 *
 * <p>PK({@code tokenHash})를 애플리케이션에서 직접 할당하므로 {@link Persistable}을 구현한다.
 * 구현하지 않으면 {@code save}/{@code saveAll} 시 Spring Data JPA가 {@code em.merge()}를 호출해
 * 매 행마다 존재 확인용 사전 {@code SELECT}를 실행하고 JDBC 배치 INSERT도 깨진다.</p>
 */
@Entity
@Table(name = "p_recap_link",
	indexes = @Index(name = "idx_recap_link_outbox_id", columnList = "outbox_id"))
@NoArgsConstructor(access = lombok.AccessLevel.PROTECTED)
@Getter
public class RecapLink implements Persistable<String> {

	@Id
	@Column(name = "token_hash", nullable = false, length = 64)
	private String tokenHash;

	@Transient
	private boolean isNew = true;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "outbox_id", nullable = false,
		foreignKey = @ForeignKey(name = "fk_recap_link_outbox"))
	private RecapDeliveryOutbox outbox;

	@Column(name = "target_month", nullable = false, length = 7)
	private String targetMonth;

	@Column(name = "user_id", nullable = false)
	private UUID userId;

	@Column(name = "expires_at", nullable = false)
	private LocalDateTime expiresAt;

	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	private RecapLink(String tokenHash, RecapDeliveryOutbox outbox, String targetMonth, UUID userId,
		LocalDateTime createdAt, LocalDateTime expiresAt) {
		this.tokenHash = tokenHash;
		this.outbox = outbox;
		this.targetMonth = targetMonth;
		this.userId = userId;
		this.createdAt = createdAt;
		this.expiresAt = expiresAt;
	}

	/** 새 열람 링크 엔티티를 만든다. 토큰 원문이 아닌 해시만 받는다 */
	public static RecapLink issue(String tokenHash, RecapDeliveryOutbox outbox, String targetMonth, UUID userId,
		LocalDateTime createdAt, LocalDateTime expiresAt) {
		return new RecapLink(tokenHash, outbox, targetMonth, userId, createdAt, expiresAt);
	}

	/** 만료 시각이 지났거나(같거나 이후) 여부 */
	public boolean isExpired(LocalDateTime now) {
		return !now.isBefore(expiresAt);
	}

	/** 이 링크가 가리키는 S3 객체 키 */
	public String fileKey() {
		return RecapFileKey.of(targetMonth, userId);
	}

	@Override
	public String getId() {
		return tokenHash;
	}

	@Override
	public boolean isNew() {
		return isNew;
	}

	@PostLoad
	@PostPersist
	private void markNotNew() {
		this.isNew = false;
	}
}

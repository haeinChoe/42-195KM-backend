package com._42195km.msa.userrecapservice.domain.model;

import java.time.LocalDateTime;
import java.util.UUID;

import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 한 달치 리캡을 사용자 한 명에게 보내는 일의 대기열(outbox). (발행, 사용자)마다 한 행이다.
 *
 * <p>id는 순차 BIGINT이다. 뒤 단계의 파티션 배치가 이 id 범위로 일을 나누기 때문에 UUID가 아니다.
 * 행은 수만 건이라 엔티티로 하나씩 만들지 않고 계산 배치가 p_recap에서 INSERT ... SELECT로 한 번에 만든다
 * (RecapPublicationWriter). 이 엔티티는 파일 배치와 발송 배치가 상태를 읽고 바꿀 때 쓴다.</p>
 *
 * <p>BaseEntity를 상속하지 않는 이유는 RecapPublication과 같다.</p>
 */
@Entity
@Table(name = "p_recap_delivery_outbox",
	uniqueConstraints = @UniqueConstraint(name = "uk_delivery_outbox_publication_user",
		columnNames = {"publication_id", "user_id"}),
	// 파티션 배치가 "이 발행의 id 구간"을 읽는 조회에 쓴다
	indexes = @Index(name = "idx_delivery_outbox_publication_id_id", columnList = "publication_id, id"))
@NoArgsConstructor(access = lombok.AccessLevel.PROTECTED)
@Getter
public class RecapDeliveryOutbox {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "publication_id", nullable = false,
		foreignKey = @ForeignKey(name = "fk_delivery_outbox_publication"))
	private RecapPublication publication;

	@Column(name = "user_id", nullable = false)
	private UUID userId;

	/** 리캡 파일(S3)이 올라간 시각. 파일 배치가 채운다 */
	@Column(name = "file_uploaded_at")
	private LocalDateTime fileUploadedAt;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private DeliveryStatus status;

	@ColumnDefault("0")
	@Column(name = "attempt_count", nullable = false)
	private int attemptCount;

	@Column(name = "last_error", length = 500)
	private String lastError;

	/** 메일 서비스(SES)가 돌려준 메시지 id */
	@Column(name = "provider_message_id", length = 100)
	private String providerMessageId;

	@Column(name = "sent_at")
	private LocalDateTime sentAt;

	@CreationTimestamp
	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	@UpdateTimestamp
	@Column(name = "updated_at", nullable = false)
	private LocalDateTime updatedAt;
}

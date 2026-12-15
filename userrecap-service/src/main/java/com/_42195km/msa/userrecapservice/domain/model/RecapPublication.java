package com._42195km.msa.userrecapservice.domain.model;

import java.time.LocalDateTime;

import org.hibernate.annotations.CreationTimestamp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 한 달치 리캡을 사용자에게 내보내는 일(파일 생성, 메일 발송)의 진행 상태. 월마다 한 행이다.
 *
 * <p>BaseEntity를 상속하지 않는다. 소프트 삭제와 생성자/수정자(auditor) 칸은 배치가 관리하는 상태 행에는 의미가 없고,
 * 행을 지우지 않고 상태만 바꾸기 때문이다. 생성·수정 시각만 직접 가진다.</p>
 *
 * <p>행은 계산 배치가 네이티브 SQL로 만든다(RecapPublicationWriter). 엔티티는 읽기와 상태 변경에 쓴다.</p>
 */
@Entity
@Table(name = "p_recap_publication", uniqueConstraints =
	@UniqueConstraint(name = "uk_recap_publication_target_month", columnNames = "target_month"))
@NoArgsConstructor(access = lombok.AccessLevel.PROTECTED)
@Getter
public class RecapPublication {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/** 리포트 대상 월 (yyyy-MM) */
	@Column(name = "target_month", nullable = false, length = 7)
	private String targetMonth;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private PublicationStatus status;

	/** 발송 대상 사용자 수 = outbox 행 수 */
	@Column(name = "recipient_count", nullable = false)
	private int recipientCount;

	@CreationTimestamp
	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	/**
	 * @UpdateTimestamp를 쓰지 않고 직접 정한다. 그 어노테이션은 값이 바뀐 엔티티에만 시각을 쓰므로,
	 * 같은 결과로 다시 계산한 경우에는 갱신 시각이 그대로 남는다.
	 */
	@Column(name = "updated_at", nullable = false)
	private LocalDateTime updatedAt;

	/** 사용자별 리캡 파일이 모두 올라갔다. 발송 단계가 이 상태를 보고 시작한다 */
	public void markFilesReady(LocalDateTime now) {
		this.status = PublicationStatus.FILES_READY;
		this.updatedAt = now;
	}

	/** 메일 발송이 시작되었다. 이 뒤로는 재계산이나 파일 재생성을 막는다 */
	public void markDelivering(LocalDateTime now) {
		this.status = PublicationStatus.DELIVERING;
		this.updatedAt = now;
	}

	/** 모든 대상의 발송(또는 건너뜀)이 실패 없이 끝났다 */
	public void markCompleted(LocalDateTime now) {
		this.status = PublicationStatus.COMPLETED;
		this.updatedAt = now;
	}

	/** 다시 계산한 결과로 되돌린다: 계산 단계 상태, 새 발송 대상 수, 갱신 시각 */
	public void markCalculated(int recipientCount, LocalDateTime now) {
		this.status = PublicationStatus.CALCULATED;
		this.recipientCount = recipientCount;
		this.updatedAt = now;
	}
}

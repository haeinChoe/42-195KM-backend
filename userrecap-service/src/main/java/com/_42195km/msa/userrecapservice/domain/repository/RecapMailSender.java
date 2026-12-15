package com._42195km.msa.userrecapservice.domain.repository;

/** 리캡 메일 발송 포트 */
public interface RecapMailSender {

	/**
	 * 메일 한 통을 보내고 공급자 메시지 id를 돌려준다.
	 * 실패하면 재시도 가능 여부를 담은 {@link RecapMailSendException}을 던진다.
	 */
	String send(RecapMailMessage message);

	record RecapMailMessage(String toEmail, String subject, String htmlBody, String textBody) {
	}

	class RecapMailSendException extends RuntimeException {

		private final boolean retryable;

		public RecapMailSendException(String message, Throwable cause, boolean retryable) {
			super(message, cause);
			this.retryable = retryable;
		}

		public boolean isRetryable() {
			return retryable;
		}
	}
}

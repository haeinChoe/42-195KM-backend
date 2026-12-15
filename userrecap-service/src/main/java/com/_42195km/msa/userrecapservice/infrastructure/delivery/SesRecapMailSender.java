package com._42195km.msa.userrecapservice.infrastructure.delivery;

import org.springframework.stereotype.Component;

import com._42195km.msa.userrecapservice.domain.repository.RecapMailSender;

import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.Body;
import software.amazon.awssdk.services.sesv2.model.Content;
import software.amazon.awssdk.services.sesv2.model.Destination;
import software.amazon.awssdk.services.sesv2.model.EmailContent;
import software.amazon.awssdk.services.sesv2.model.Message;
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest;
import software.amazon.awssdk.services.sesv2.model.SendEmailResponse;
import software.amazon.awssdk.services.sesv2.model.SesV2Exception;

/** AWS SES v2 {@link SesV2Client}로 메일을 보낸다 */
@Component
public class SesRecapMailSender implements RecapMailSender {

	private static final String UTF_8 = "UTF-8";

	private final SesV2Client sesClient;
	private final RecapDeliveryProperties properties;

	public SesRecapMailSender(SesV2Client recapSesClient, RecapDeliveryProperties properties) {
		this.sesClient = recapSesClient;
		this.properties = properties;
	}

	@Override
	public String send(RecapMailMessage message) {
		if (!properties.ses().hasFromAddress()) {
			throw new IllegalStateException("recap.delivery.ses.from-address가 설정되지 않았습니다.");
		}
		SendEmailRequest request = SendEmailRequest.builder()
			.fromEmailAddress(properties.ses().fromAddress())
			.destination(Destination.builder().toAddresses(message.toEmail()).build())
			.content(EmailContent.builder()
				.simple(Message.builder()
					.subject(utf8Content(message.subject()))
					.body(Body.builder()
						.html(utf8Content(message.htmlBody()))
						.text(utf8Content(message.textBody()))
						.build())
					.build())
				.build())
			.build();
		try {
			SendEmailResponse response = sesClient.sendEmail(request);
			return response.messageId();
		} catch (SesV2Exception e) {
			int status = e.statusCode();
			boolean retryable = status == 429 || status >= 500;
			throw new RecapMailSendException("SES 발송 실패(status=" + status + "): " + e.getMessage(), e, retryable);
		} catch (SdkClientException e) {
			throw new RecapMailSendException("SES 연결/클라이언트 오류: " + e.getMessage(), e, true);
		}
	}

	private static Content utf8Content(String data) {
		return Content.builder().data(data).charset(UTF_8).build();
	}
}

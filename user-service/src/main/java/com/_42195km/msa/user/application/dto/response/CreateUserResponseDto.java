package com._42195km.msa.user.application.dto.response;

import java.util.Date;
import java.util.UUID;

import com._42195km.msa.user.domain.model.Gender;
import com._42195km.msa.user.domain.model.User;
import com._42195km.msa.user.domain.model.UserRole;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

@Builder
@Getter
@AllArgsConstructor
public class CreateUserResponseDto {

	private UUID id;

	private String username;

	// private String password;

	private String email;

	// 실제 JSON은 java.sql.Date라 "1995-01-01" 형태다 (기본 문서는 date-time으로 적는다)
	@Schema(type = "string", format = "date", example = "1995-01-01")
	private Date birth;

	private Gender gender;

	private UserRole role;

	private String mediaId;

	private String phone;

	public static CreateUserResponseDto fromUser(User savedUser) {
		return CreateUserResponseDto.builder()
			.id(savedUser.getId())
			.username(savedUser.getUsername())
			// .password(savedUser.getPassword())
			.email(savedUser.getEmail())
			.birth(savedUser.getBirth())
			.gender(savedUser.getGender())
			.role(savedUser.getRole())
			.mediaId(savedUser.getMediaId())
			.phone(savedUser.getPhone())
			.build();
	}
}

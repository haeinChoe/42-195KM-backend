package com._42195km.msa.runningrecordservice.infrastructure.config;

import java.time.Duration;
import java.util.List;

import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.BooleanSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;

/**
 * Swagger 문서가 실제 JSON과 어긋나는 두 곳을 맞춘다. 응답 JSON 자체는 바꾸지 않고 문서만 고친다.
 * <ul>
 *   <li>Duration(timer): 실제 JSON은 "PT30M" 문자열인데, 기본 문서는 seconds/nano/units 객체로 그린다.</li>
 *   <li>Page의 sort: 실제 JSON은 Order 배열(정렬하지 않으면 [])인데, 기본 문서는 {empty, sorted, unsorted} 객체로 그린다.</li>
 * </ul>
 * 어긋난 채로 두면 문서로 만든 프론트엔드 클라이언트가 timer를 객체로 보내 요청이 실패한다.
 */
@Configuration
public class OpenApiConfig {

	private static final String SORT_SCHEMA = "SortObject";
	private static final String ORDER_SCHEMA = "SortOrder";

	static {
		SpringDocUtils.getConfig().replaceWithSchema(Duration.class,
			new StringSchema().format("duration").example("PT30M"));
	}

	@Bean
	public OpenApiCustomizer pageSortAsArrayCustomizer() {
		return openApi -> {
			if (openApi.getComponents() == null || openApi.getComponents().getSchemas() == null) {
				return;
			}
			var schemas = openApi.getComponents().getSchemas();
			schemas.values().forEach(schema -> {
				if (schema.getProperties() == null) {
					return;
				}
				schema.getProperties().replaceAll((name, property) ->
					isSortObjectRef((Schema<?>)property)
						? new ArraySchema().items(new Schema<>().$ref("#/components/schemas/" + ORDER_SCHEMA))
						: (Schema<?>)property);
			});
			schemas.remove(SORT_SCHEMA);
			// Spring Data의 Sort.Order를 Jackson이 직렬화한 모양
			schemas.put(ORDER_SCHEMA, new ObjectSchema()
				.addProperty("property", new StringSchema())
				.addProperty("direction", new StringSchema()._enum(List.of("ASC", "DESC")))
				.addProperty("ignoreCase", new BooleanSchema())
				.addProperty("nullHandling", new StringSchema()._enum(List.of("NATIVE", "NULLS_FIRST", "NULLS_LAST")))
				.addProperty("ascending", new BooleanSchema())
				.addProperty("descending", new BooleanSchema()));
		};
	}

	private boolean isSortObjectRef(Schema<?> property) {
		return property.get$ref() != null && property.get$ref().endsWith("/" + SORT_SCHEMA);
	}
}

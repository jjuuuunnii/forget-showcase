package com.forget.common.annotation.bean;

import org.springframework.stereotype.Component;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * UseCase 인터페이스 구현체에 사용 (모듈 내부용).
 * 같은 모듈의 Controller만 호출 가능.
 */
@Target({ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Component
public @interface UseCase {
}

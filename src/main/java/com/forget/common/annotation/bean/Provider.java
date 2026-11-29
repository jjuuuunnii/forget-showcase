package com.forget.common.annotation.bean;

import org.springframework.stereotype.Component;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 모듈간 데이터 제공자 구현체에 사용.
 * api/{Domain}Provider 인터페이스의 구현체(core/adapter/in/provider/)에 부착.
 */
@Target({ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Component
public @interface Provider {
}

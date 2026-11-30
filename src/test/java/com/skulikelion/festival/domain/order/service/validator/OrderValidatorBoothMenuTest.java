/* 
 * Copyright (c) SKU LIKELION 
 */
package com.skulikelion.festival.domain.order.service.validator;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.skulikelion.festival.domain.booth.entity.Booth;
import com.skulikelion.festival.domain.booth.entity.BoothMenu;
import com.skulikelion.festival.domain.order.exception.OrderErrorCode;
import com.skulikelion.festival.global.exception.CustomException;

/** LLD-0011 13.1 U1, U2 */
@DisplayName("OrderValidator의 메뉴 부스 소속 검증은")
class OrderValidatorBoothMenuTest {

  private static final Long BOOTH_ID = 21L;
  private final OrderValidator orderValidator = new OrderValidator();

  private static BoothMenu menuOf(Long menuId, Long boothId) {
    return BoothMenu.builder().id(menuId).booth(Booth.builder().id(boothId).build()).build();
  }

  @Test
  @DisplayName("모든 메뉴가 그 부스 소속이면 통과한다")
  void passesWhenAllMenusBelongToBooth() {
    List<BoothMenu> menus = List.of(menuOf(1L, BOOTH_ID), menuOf(2L, BOOTH_ID));

    assertThatCode(() -> orderValidator.validateBoothMenusBelongToBooth(BOOTH_ID, menus))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("다른 부스 메뉴가 하나라도 섞이면 ORDER_MENU_NOT_IN_BOOTH를 던진다")
  void rejectsWhenAnyMenuBelongsToOtherBooth() {
    List<BoothMenu> menus = List.of(menuOf(1L, BOOTH_ID), menuOf(99L, 777L));

    assertThatThrownBy(() -> orderValidator.validateBoothMenusBelongToBooth(BOOTH_ID, menus))
        .isInstanceOf(CustomException.class)
        .extracting(e -> ((CustomException) e).getErrorCode())
        .isEqualTo(OrderErrorCode.ORDER_MENU_NOT_IN_BOOTH);
  }
}

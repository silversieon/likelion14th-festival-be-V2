/* 
 * Copyright (c) SKU LIKELION 
 */
package com.skulikelion.festival.domain.order.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import com.skulikelion.festival.domain.booth.entity.Booth;
import com.skulikelion.festival.domain.booth.entity.BoothMenu;
import com.skulikelion.festival.domain.booth.enums.BoothStatus;
import com.skulikelion.festival.domain.booth.repository.BoothMenuRepository;
import com.skulikelion.festival.domain.booth.repository.BoothOperationRepository;
import com.skulikelion.festival.domain.booth.repository.BoothRepository;
import com.skulikelion.festival.domain.order.dto.request.OrderCreateRequest;
import com.skulikelion.festival.domain.order.dto.request.OrderItemCreateRequest;
import com.skulikelion.festival.domain.order.exception.OrderErrorCode;
import com.skulikelion.festival.domain.order.mapper.OrderEventMapper;
import com.skulikelion.festival.domain.order.mapper.OrderMapper;
import com.skulikelion.festival.domain.order.repository.OrderItemRepository;
import com.skulikelion.festival.domain.order.repository.OrderItemUnitRepository;
import com.skulikelion.festival.domain.order.repository.OrderRepository;
import com.skulikelion.festival.domain.order.service.processor.OrderProcessor;
import com.skulikelion.festival.domain.order.service.validator.OrderValidator;
import com.skulikelion.festival.global.exception.CustomException;

/** LLD-0011 13.1 U3 */
@ExtendWith(MockitoExtension.class)
@DisplayName("OrderProcessor는 다른 부스 메뉴가 섞인 주문을")
class OrderProcessorBoothMenuTest {

  private static final Long BOOTH_ID = 21L;

  @Mock private BoothRepository boothRepository;
  @Mock private BoothMenuRepository boothMenuRepository;
  @Mock private OrderMapper orderMapper;
  @Mock private OrderItemRepository orderItemRepository;
  @Mock private OrderItemUnitRepository orderItemUnitRepository;
  @Mock private OrderEventMapper orderEventMapper;
  @Mock private ApplicationEventPublisher eventPublisher;
  @Mock private BoothOperationRepository boothOperationRepository;
  @Mock private OrderRepository orderRepository;
  @Spy private OrderValidator orderValidator = new OrderValidator();

  @InjectMocks private OrderProcessor orderProcessor;

  @Test
  @DisplayName("거절하고 주문·항목·단위를 하나도 저장하지 않는다")
  void rejectsAndSavesNothing() {
    Booth booth =
        Booth.builder().id(BOOTH_ID).boothStatus(BoothStatus.OPEN).orderEnabled(true).build();
    given(boothRepository.findById(BOOTH_ID)).willReturn(Optional.of(booth));
    BoothMenu own = BoothMenu.builder().id(1L).booth(booth).build();
    BoothMenu foreign = BoothMenu.builder().id(2L).booth(Booth.builder().id(777L).build()).build();
    given(boothMenuRepository.findAllById(List.of(1L, 2L))).willReturn(List.of(own, foreign));
    OrderCreateRequest request =
        new OrderCreateRequest(
            1,
            2,
            "홍길동",
            "010-1234-5678",
            2000,
            null,
            List.of(
                new OrderItemCreateRequest(1L, 1, 1000, 1000),
                new OrderItemCreateRequest(2L, 1, 1000, 1000)));

    assertThatThrownBy(() -> orderProcessor.processOrder(BOOTH_ID, request))
        .isInstanceOf(CustomException.class)
        .extracting(e -> ((CustomException) e).getErrorCode())
        .isEqualTo(OrderErrorCode.ORDER_MENU_NOT_IN_BOOTH);

    verify(orderRepository, never()).save(any());
    verify(orderItemRepository, never()).saveAll(anyIterable());
    verify(orderItemUnitRepository, never()).saveAll(anyIterable());
  }
}

/* 
 * Copyright (c) SKU LIKELION 
 */
package com.skulikelion.festival.domain.order.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.LocalDateTime;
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
import com.skulikelion.festival.domain.booth.repository.BoothRepository;
import com.skulikelion.festival.domain.manager.entity.enums.Role;
import com.skulikelion.festival.domain.order.entity.Order;
import com.skulikelion.festival.domain.order.entity.enums.OrderStatus;
import com.skulikelion.festival.domain.order.repository.OrderRepository;
import com.skulikelion.festival.domain.statistics.service.SalesSummaryService;
import com.skulikelion.festival.domain.university.entity.Department;
import com.skulikelion.festival.domain.university.entity.University;
import com.skulikelion.festival.domain.university.enums.Region;
import com.skulikelion.festival.global.security.AuthPrincipal;
import com.skulikelion.festival.global.security.BoothOwnershipValidator;

/** 주문 상태 변경이 매출 사전 집계를 갱신하는지 검증합니다. (LLD-0008 13.1 U4) */
@ExtendWith(MockitoExtension.class)
@DisplayName("주문 상태 변경은")
class OrderServiceSalesSummaryTest {

  private static final Long DEPARTMENT_ID = 12L;
  private static final Long ORDER_ID = 3L;

  @Mock private OrderRepository orderRepository;
  @Mock private BoothRepository boothRepository;
  @Mock private ApplicationEventPublisher eventPublisher;
  @Mock private SalesSummaryService salesSummaryService;
  @Spy private BoothOwnershipValidator boothOwnershipValidator = new BoothOwnershipValidator();

  @InjectMocks private OrderServiceImpl orderService;

  private AuthPrincipal manager() {
    University university = University.builder().id(1L).name("서경대학교").region(Region.SEOUL).build();
    Department department =
        Department.builder().id(DEPARTMENT_ID).university(university).name("소프트웨어학과").build();
    given(boothRepository.findByDepartmentId(DEPARTMENT_ID))
        .willReturn(Optional.of(Booth.builder().id(5L).department(department).build()));
    return new AuthPrincipal(1024L, DEPARTMENT_ID, 1L, Role.BOOTH_MANAGER);
  }

  private static final LocalDateTime COMPLETED_AT = LocalDateTime.of(2026, 5, 13, 19, 37);

  private void orderIn(OrderStatus status) {
    Order order = mock(Order.class);
    given(order.getOrderStatus()).willReturn(status);
    lenient().when(order.getCompletedAt()).thenReturn(COMPLETED_AT);
    lenient().when(order.getTotalOrderPrice()).thenReturn(39000);
    given(orderRepository.findById(ORDER_ID)).willReturn(Optional.of(order));
  }

  @Test
  @DisplayName("상태가 실제로 바뀌면 엔티티의 완료 시각·주문 금액과 이전·이후 상태를 매출 집계에 넘긴다")
  void appliesSalesSummary_whenStatusChanges() {
    AuthPrincipal principal = manager();
    orderIn(OrderStatus.COOKING);

    orderService.updateOrderStatus(principal, ORDER_ID, OrderStatus.COMPLETED);

    verify(salesSummaryService)
        .applyStatusChange(
            ORDER_ID, COMPLETED_AT, 39000, OrderStatus.COOKING, OrderStatus.COMPLETED);
  }

  @Test
  @DisplayName("같은 상태로의 변경이면 매출 집계를 건드리지 않는다")
  void skipsSalesSummary_whenStatusUnchanged() {
    AuthPrincipal principal = manager();
    orderIn(OrderStatus.COMPLETED);

    orderService.updateOrderStatus(principal, ORDER_ID, OrderStatus.COMPLETED);

    verify(salesSummaryService, never()).applyStatusChange(any(), any(), any(), any(), any());
  }
}

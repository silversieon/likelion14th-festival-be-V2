/* 
 * Copyright (c) SKU LIKELION 
 */
package com.skulikelion.festival.domain.statistics.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.skulikelion.festival.domain.order.entity.enums.OrderStatus;
import com.skulikelion.festival.domain.statistics.repository.SalesSummaryRepository;

/** LLD-0008 13.1 U1 ~ U3, LLD-0009 13.1 U1 ~ U4 */
@ExtendWith(MockitoExtension.class)
@DisplayName("매출 집계 서비스는")
class SalesSummaryServiceImplTest {

  private static final Long ORDER_ID = 7L;
  private static final LocalDateTime COMPLETED_AT = LocalDateTime.of(2026, 5, 13, 19, 37, 12);
  private static final LocalDateTime BUCKET = LocalDateTime.of(2026, 5, 13, 19, 0);
  private static final Integer TOTAL = 23000;

  @Mock private SalesSummaryRepository salesSummaryRepository;

  @InjectMocks private SalesSummaryServiceImpl salesSummaryService;

  @Test
  @DisplayName("주문이 완료되면 부스 → 메뉴 → 완료 시각의 시 버킷 순으로 +1배 반영한다")
  void addsWhenCompleted() {
    salesSummaryService.applyStatusChange(
        ORDER_ID, COMPLETED_AT, TOTAL, OrderStatus.COOKING, OrderStatus.COMPLETED);

    InOrder inOrder = inOrder(salesSummaryRepository);
    inOrder.verify(salesSummaryRepository).applyBoothSales(ORDER_ID, 1);
    inOrder.verify(salesSummaryRepository).applyMenuSales(ORDER_ID, 1);
    inOrder.verify(salesSummaryRepository).applyHourlySales(BUCKET, 23000L, 1);
  }

  @Test
  @DisplayName("완료가 조리 중으로 되돌려지면 원래 완료 시각의 시 버킷에서 -1배 반영한다")
  void subtractsWhenCompletionReverted() {
    salesSummaryService.applyStatusChange(
        ORDER_ID, COMPLETED_AT, TOTAL, OrderStatus.COMPLETED, OrderStatus.COOKING);

    verify(salesSummaryRepository).applyBoothSales(ORDER_ID, -1);
    verify(salesSummaryRepository).applyMenuSales(ORDER_ID, -1);
    verify(salesSummaryRepository).applyHourlySales(BUCKET, 23000L, -1);
  }

  @Test
  @DisplayName("완료 시각이 없으면 시 버킷만 건너뛰고 부스·메뉴는 반영한다")
  void skipsHourlyBucket_whenCompletedAtMissing() {
    salesSummaryService.applyStatusChange(
        ORDER_ID, null, TOTAL, OrderStatus.COMPLETED, OrderStatus.COOKING);

    verify(salesSummaryRepository).applyBoothSales(ORDER_ID, -1);
    verify(salesSummaryRepository).applyMenuSales(ORDER_ID, -1);
    verify(salesSummaryRepository, never()).applyHourlySales(any(), anyLong(), anyInt());
  }

  @ParameterizedTest(name = "{0} → {1}")
  @CsvSource({
    "WAITING, COOKING",
    "COOKING, CANCELED",
    "WAITING, CANCELED",
    "CANCELED, WAITING",
    "COMPLETED, COMPLETED"
  })
  @DisplayName("완료 여부가 바뀌지 않는 전이는 반영하지 않는다")
  void ignoresTransitionsNotTouchingCompletion(OrderStatus previous, OrderStatus next) {
    salesSummaryService.applyStatusChange(ORDER_ID, COMPLETED_AT, TOTAL, previous, next);

    verify(salesSummaryRepository, never()).applyBoothSales(anyLong(), anyInt());
    verify(salesSummaryRepository, never()).applyMenuSales(anyLong(), anyInt());
    verify(salesSummaryRepository, never()).applyHourlySales(any(), anyLong(), anyInt());
  }
}

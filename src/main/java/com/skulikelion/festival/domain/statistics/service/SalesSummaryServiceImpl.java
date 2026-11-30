/* 
 * Copyright (c) SKU LIKELION 
 */
package com.skulikelion.festival.domain.statistics.service;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.skulikelion.festival.domain.order.entity.enums.OrderStatus;
import com.skulikelion.festival.domain.statistics.repository.SalesSummaryRepository;

import lombok.RequiredArgsConstructor;

/**
 * 주문 상태 변경 트랜잭션 안에서 매출 사전 집계를 증감합니다. 이벤트 리스너({@code AFTER_COMMIT})로 빼지 않는다 — 빼면 주문과 통계가 어긋날 수 있다.
 * (ADR-0006 구현 규칙)
 *
 * @since 2026.11.30
 */
@Service
@RequiredArgsConstructor
public class SalesSummaryServiceImpl implements SalesSummaryService {

  /** 완료될 때 더하는 배수. */
  private static final int ADD = 1;

  /** 완료가 풀릴 때 빼는 배수. */
  private static final int SUBTRACT = -1;

  private final SalesSummaryRepository salesSummaryRepository;

  @Override
  @Transactional
  public void applyStatusChange(
      Long orderId,
      LocalDateTime completedAt,
      Integer totalOrderPrice,
      OrderStatus previousStatus,
      OrderStatus newStatus) {
    boolean wasCompleted = previousStatus == OrderStatus.COMPLETED;
    boolean isCompleted = newStatus == OrderStatus.COMPLETED;
    if (wasCompleted == isCompleted) {
      return;
    }
    int sign = isCompleted ? ADD : SUBTRACT;
    // 잠금 순서를 항상 부스 → 메뉴 → 시 버킷으로 고정해 교착 가능성을 줄인다 (LLD-0008 11장, LLD-0009 11장)
    salesSummaryRepository.applyBoothSales(orderId, sign);
    salesSummaryRepository.applyMenuSales(orderId, sign);
    if (completedAt != null) {
      salesSummaryRepository.applyHourlySales(
          completedAt.truncatedTo(ChronoUnit.HOURS), totalOrderPrice.longValue(), sign);
    }
  }
}

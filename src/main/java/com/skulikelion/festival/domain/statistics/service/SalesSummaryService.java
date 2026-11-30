/* 
 * Copyright (c) SKU LIKELION 
 */
package com.skulikelion.festival.domain.statistics.service;

import java.time.LocalDateTime;

import com.skulikelion.festival.domain.order.entity.enums.OrderStatus;

/**
 * 주문의 완료 여부 변화를 매출 사전 집계 테이블에 반영합니다. (ADR-0006, LLD-0008)
 *
 * @since 2026.11.30
 */
public interface SalesSummaryService {

  /**
   * 완료가 되면(+1배), 완료가 풀리면(−1배) 그 주문의 항목을 부스·메뉴 집계에 반영한다. 완료 여부가 바뀌지 않으면 아무것도 하지 않는다. 호출자의 트랜잭션에
   * 참여한다. (LLD-0008 R2)
   */
  void applyStatusChange(
      Long orderId,
      LocalDateTime completedAt,
      Integer totalOrderPrice,
      OrderStatus previousStatus,
      OrderStatus newStatus);
}

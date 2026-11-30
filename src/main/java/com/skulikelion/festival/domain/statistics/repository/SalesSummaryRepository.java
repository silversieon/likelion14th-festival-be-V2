/* 
 * Copyright (c) SKU LIKELION 
 */
package com.skulikelion.festival.domain.statistics.repository;

import java.time.LocalDateTime;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import com.skulikelion.festival.domain.order.entity.Order;

/**
 * 매출 사전 집계 테이블({@code booth_sales_summary}, {@code menu_sales_summary})을 증감하는 Repository 입니다.
 * (LLD-0008)
 *
 * @since 2026.11.30
 */
public interface SalesSummaryRepository extends Repository<Order, Long> {

  /**
   * 주문 하나의 항목을 부스별로 모아 {@code sign}(+1/−1)배만큼 부스 집계에 반영한다.
   *
   * <p>행이 없으면 만들고 있으면 원자적으로 더한다({@code col = col + ?}). 한 주문에 부스 메뉴가 있으면 그 부스의 주문 수는 {@code sign}만큼
   * 바뀐다. (LLD-0008 R3, R4)
   */
  @Modifying
  @Query(
      value =
          """
          INSERT INTO booth_sales_summary (booth_id, total_sales, order_count, total_quantity)
          SELECT dt.booth_id, dt.delta_sales, dt.delta_order_count, dt.delta_quantity FROM (
            SELECT bm.booth_id AS booth_id,
                   :sign * SUM(oi.total_order_item_price) AS delta_sales,
                   :sign AS delta_order_count,
                   :sign * SUM(oi.quantity) AS delta_quantity
            FROM order_items oi
            JOIN booth_menu bm ON bm.id = oi.booth_menu_id
            WHERE oi.order_id = :orderId
            GROUP BY bm.booth_id
          ) dt
          ON DUPLICATE KEY UPDATE total_sales = booth_sales_summary.total_sales + dt.delta_sales,
                                  order_count = booth_sales_summary.order_count + dt.delta_order_count,
                                  total_quantity = booth_sales_summary.total_quantity + dt.delta_quantity
          """,
      nativeQuery = true)
  int applyBoothSales(@Param("orderId") Long orderId, @Param("sign") int sign);

  /** 주문 하나의 항목을 메뉴별로 모아 {@code sign}(+1/−1)배만큼 메뉴 집계에 반영한다. */
  @Modifying
  @Query(
      value =
          """
          INSERT INTO menu_sales_summary (booth_menu_id, quantity, sales)
          SELECT dt.booth_menu_id, dt.delta_quantity, dt.delta_sales FROM (
            SELECT oi.booth_menu_id AS booth_menu_id,
                   :sign * SUM(oi.quantity) AS delta_quantity,
                   :sign * SUM(oi.total_order_item_price) AS delta_sales
            FROM order_items oi
            WHERE oi.order_id = :orderId
              AND oi.booth_menu_id IS NOT NULL
            GROUP BY oi.booth_menu_id
          ) dt
          ON DUPLICATE KEY UPDATE quantity = menu_sales_summary.quantity + dt.delta_quantity,
                                  sales = menu_sales_summary.sales + dt.delta_sales
          """,
      nativeQuery = true)
  int applyMenuSales(@Param("orderId") Long orderId, @Param("sign") int sign);

  /** 완료 시각의 시 버킷 {@code salesHour}에 주문 금액·건수를 {@code sign}(+1/−1)배만큼 반영한다. (LLD-0009) */
  @Modifying
  @Query(
      value =
          """
          INSERT INTO hourly_sales_summary (sales_hour, total_sales, order_count)
          SELECT dt.sales_hour, dt.delta_sales, dt.delta_order_count FROM (
            SELECT :salesHour AS sales_hour,
                   :sign * :totalOrderPrice AS delta_sales,
                   :sign AS delta_order_count
          ) dt
          ON DUPLICATE KEY UPDATE total_sales = hourly_sales_summary.total_sales + dt.delta_sales,
                                  order_count = hourly_sales_summary.order_count + dt.delta_order_count
          """,
      nativeQuery = true)
  int applyHourlySales(
      @Param("salesHour") LocalDateTime salesHour,
      @Param("totalOrderPrice") long totalOrderPrice,
      @Param("sign") int sign);
}

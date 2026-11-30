/* 
 * Copyright (c) SKU LIKELION 
 */
package com.skulikelion.festival.domain.order.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.skulikelion.festival.domain.order.dto.response.CanceledOrderResponse;
import com.skulikelion.festival.domain.order.dto.response.CompletedOrderResponse;
import com.skulikelion.festival.domain.order.dto.response.CookingOrderResponse;
import com.skulikelion.festival.domain.order.dto.response.SalesResponse;
import com.skulikelion.festival.domain.order.dto.response.WaitingOrderResponse;
import com.skulikelion.festival.domain.order.entity.Order;

public interface OrderRepository extends JpaRepository<Order, Long> {

  @Query(
      """

      SELECT new com.skulikelion.festival.domain.order.dto.response.WaitingOrderResponse(
          o.id, o.tableNumber, o.numOfPeople, o.customerName,
          o.customerPhoneNumber, o.createdAt, o.totalOrderPrice)
      FROM Order o
      WHERE o.booth.id = :boothId
        AND o.orderStatus = com.skulikelion.festival.domain.order.entity.enums.OrderStatus.WAITING
        AND (:lastCreatedAt IS NULL
             OR o.createdAt > :lastCreatedAt
             OR (o.createdAt = :lastCreatedAt AND o.id > :lastOrderId))
      ORDER BY o.createdAt ASC, o.id ASC
      LIMIT :sizePlusOne
      """)
  List<WaitingOrderResponse> findWaitingOrdersByBoothId(
      @Param("boothId") Long boothId,
      @Param("lastCreatedAt") LocalDateTime lastCreatedAt,
      @Param("lastOrderId") Long lastOrderId,
      @Param("sizePlusOne") Integer sizePlusOne);

  @Query(
      """

      SELECT new com.skulikelion.festival.domain.order.dto.response.CookingOrderResponse(
          o.id, o.tableNumber, o.numOfPeople, o.customerName,
          o.customerPhoneNumber, o.createdAt, o.totalOrderPrice, o.modifiedAt)
      FROM Order o
      WHERE o.booth.id = :boothId
        AND o.orderStatus = com.skulikelion.festival.domain.order.entity.enums.OrderStatus.COOKING
        AND (:lastModifiedAt IS NULL
             OR o.modifiedAt > :lastModifiedAt
             OR (o.modifiedAt = :lastModifiedAt AND o.id > :lastOrderId))
      ORDER BY o.modifiedAt ASC, o.id ASC
      LIMIT :sizePlusOne
      """)
  List<CookingOrderResponse> findCookingOrdersByBoothId(
      @Param("boothId") Long boothId,
      @Param("lastModifiedAt") LocalDateTime lastModifiedAt,
      @Param("lastOrderId") Long lastOrderId,
      @Param("sizePlusOne") Integer sizePlusOne);

  @Query(
      """

      SELECT new com.skulikelion.festival.domain.order.dto.response.CompletedOrderResponse(
          o.id, o.tableNumber, o.numOfPeople, o.customerName,
          o.customerPhoneNumber, o.totalOrderPrice, o.createdAt, o.completedAt)
      FROM Order o
      WHERE o.booth.id = :boothId
        AND o.orderStatus = com.skulikelion.festival.domain.order.entity.enums.OrderStatus.COMPLETED
        AND (:orderDate IS NULL OR FUNCTION('DATE', o.createdAt) = :orderDate)
        AND (:keyword IS NULL OR o.customerName LIKE CONCAT('%', :keyword, '%')
             OR o.customerPhoneNumber LIKE CONCAT('%', :keyword, '%'))
        AND (:lastCompletedAt IS NULL
             OR o.completedAt < :lastCompletedAt
             OR (o.completedAt = :lastCompletedAt AND o.id < :lastOrderId))
      ORDER BY o.completedAt DESC, o.id DESC
      LIMIT :sizePlusOne
      """)
  List<CompletedOrderResponse> findCompletedOrdersByBoothIdAndDateAndKeyword(
      @Param("boothId") Long boothId,
      @Param("orderDate") LocalDate orderDate,
      @Param("keyword") String keyword,
      @Param("lastCompletedAt") LocalDateTime lastCompletedAt,
      @Param("lastOrderId") Long lastOrderId,
      @Param("sizePlusOne") Integer sizePlusOne);

  @Query(
      """

      SELECT new com.skulikelion.festival.domain.order.dto.response.CanceledOrderResponse(
          o.id, o.tableNumber, o.numOfPeople, o.customerName,
          o.customerPhoneNumber, o.totalOrderPrice, o.createdAt, o.canceledAt,
          o.orderCancelReason)
      FROM Order o
      WHERE o.booth.id = :boothId
        AND o.orderStatus = com.skulikelion.festival.domain.order.entity.enums.OrderStatus.CANCELED
        AND (:orderDate IS NULL OR FUNCTION('DATE', o.createdAt) = :orderDate)
        AND (:keyword IS NULL OR o.customerName LIKE CONCAT('%', :keyword, '%')
             OR o.customerPhoneNumber LIKE CONCAT('%', :keyword, '%'))
        AND (:lastCanceledAt IS NULL
             OR o.canceledAt < :lastCanceledAt
             OR (o.canceledAt = :lastCanceledAt AND o.id < :lastOrderId))
      ORDER BY o.canceledAt DESC, o.id DESC
      LIMIT :sizePlusOne
      """)
  List<CanceledOrderResponse> findCanceledOrdersByBoothIdAndDateAndKeyword(
      @Param("boothId") Long boothId,
      @Param("orderDate") LocalDate orderDate,
      @Param("keyword") String keyword,
      @Param("lastCanceledAt") LocalDateTime lastCanceledAt,
      @Param("lastOrderId") Long lastOrderId,
      @Param("sizePlusOne") Integer sizePlusOne);

  @Query(
      """

      SELECT new com.skulikelion.festival.domain.order.dto.response.SalesResponse(SUM(o.totalOrderPrice))
      FROM Order o
      WHERE o.booth.id = :boothId
        AND o.orderStatus = com.skulikelion.festival.domain.order.entity.enums.OrderStatus.COMPLETED
      """)
  SalesResponse findCompletedOrderTotalAmountByBoothId(@Param("boothId") Long boothId);

  @Query(
      """

      SELECT new com.skulikelion.festival.domain.order.dto.response.SalesResponse(SUM(o.totalOrderPrice))
      FROM Order o
      WHERE o.booth.id = :boothId
        AND o.orderStatus = com.skulikelion.festival.domain.order.entity.enums.OrderStatus.COMPLETED
        AND o.completedAt >= :startDate
        AND o.completedAt < :endDate
      """)
  SalesResponse findCompletedOrderTotalAmountByBoothIdAndDate(
      @Param("boothId") Long boothId,
      @Param("startDate") LocalDateTime startDate,
      @Param("endDate") LocalDateTime endDate);

  @Query(
      """

      SELECT COALESCE(SUM(o.totalOrderPrice), 0L)
      FROM Order o
      WHERE o.booth.id = :boothId
        AND o.orderStatus = com.skulikelion.festival.domain.order.entity.enums.OrderStatus.COMPLETED
      """)
  Long findTotalSalesByBoothId(@Param("boothId") Long boothId);

  @Query(
      """

      SELECT COALESCE(SUM(o.totalOrderPrice), 0L)
      FROM Order o
      WHERE o.booth.id = :boothId
        AND o.orderStatus = com.skulikelion.festival.domain.order.entity.enums.OrderStatus.COMPLETED
        AND o.completedAt >= :startDate
        AND o.completedAt < :endDate
      """)
  Long findTotalSalesByBoothIdAndDateBetween(
      @Param("boothId") Long boothId,
      @Param("startDate") LocalDateTime startDate,
      @Param("endDate") LocalDateTime endDate);
}

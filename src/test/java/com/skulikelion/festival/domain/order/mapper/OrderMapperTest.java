/* 
 * Copyright (c) SKU LIKELION 
 */
package com.skulikelion.festival.domain.order.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.skulikelion.festival.domain.booth.entity.Booth;
import com.skulikelion.festival.domain.order.dto.request.OrderCreateRequest;
import com.skulikelion.festival.domain.order.entity.Order;
import com.skulikelion.festival.domain.order.entity.enums.OrderStatus;
import com.skulikelion.festival.global.common.pagenation.CursorCodec;

/** LLD-0010 13.1 U1 */
@DisplayName("OrderMapper는")
class OrderMapperTest {

  private final OrderMapper orderMapper = new OrderMapper(mock(CursorCodec.class));

  @Test
  @DisplayName("주문을 만들 때 경로의 부스를 주문에 저장한다")
  void storesBoothOnOrder() {
    Booth booth = Booth.builder().id(21L).build();
    OrderCreateRequest request =
        new OrderCreateRequest(3, 2, "홍길동", "010-1234-5678", 9000, null, List.of());

    Order order = orderMapper.createOrderFromOrderCreateRequest(request, booth);

    assertThat(order.getBooth()).isSameAs(booth);
    assertThat(order.getOrderStatus()).isEqualTo(OrderStatus.WAITING);
    assertThat(order.getTotalOrderPrice()).isEqualTo(9000);
  }
}

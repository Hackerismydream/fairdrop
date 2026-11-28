package com.fairdrop.store;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fairdrop.auth.PublicApi;
import java.time.LocalTime;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/stores")
public class StoreController {

    private final StoreMapper storeMapper;

    public StoreController(StoreMapper storeMapper) {
        this.storeMapper = storeMapper;
    }

    /** 门店列表。门店数量少，这一批直接查库；「附近门店」在后续章节用 GEO 做。 */
    @PublicApi
    @GetMapping
    public List<StoreView> list() {
        return storeMapper.selectList(new LambdaQueryWrapper<Store>().orderByAsc(Store::getId)).stream()
                .map(StoreView::of)
                .toList();
    }

    public record StoreView(Long id, String name, Double x, Double y, String address,
                            LocalTime openTime, LocalTime closeTime) {
        static StoreView of(Store s) {
            return new StoreView(s.getId(), s.getName(), s.getX(), s.getY(), s.getAddress(),
                    s.getOpenTime(), s.getCloseTime());
        }
    }
}

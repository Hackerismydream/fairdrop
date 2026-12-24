package com.fairdrop.store;

import com.fairdrop.auth.PublicApi;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 用户端的门店接口。管理端在 {@link AdminStoreController}。 */
@RestController
@RequestMapping("/api/stores")
public class StoreController {

    private final StoreService storeService;

    public StoreController(StoreService storeService) {
        this.storeService = storeService;
    }

    /** 启用的门店，公开。 */
    @PublicApi
    @GetMapping
    public List<StoreView> list() {
        return storeService.listEnabled();
    }
}

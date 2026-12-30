package com.fams.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fams.loss.LossService;
import com.fams.repair.FactoryRepairLossPort;
import com.fams.repair.InternalRepairLossPort;
import com.fams.repair.RepairFactoryService;
import com.fams.repair.RepairScrapPort;
import com.fams.repair.RepairService;
import com.fams.scrap.ScrapInitialPort;
import com.fams.scrap.ScrapReviewService;
import com.fams.scrap.ScrapService;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

class RepairPortBoundaryTest {
    @Test
    void lossAndScrapInjectOnlyTheirRepairContracts() {
        for (Class<?> consumer : List.of(LossService.class, ScrapInitialPort.class, ScrapService.class,
                ScrapReviewService.class)) {
            var parameters = Arrays.stream(consumer.getDeclaredConstructors())
                    .flatMap(constructor -> Arrays.stream(constructor.getParameterTypes())).toList();
            assertFalse(parameters.contains(RepairService.class), consumer.getName());
            assertFalse(parameters.contains(RepairFactoryService.class), consumer.getName());
            if (consumer == LossService.class) {
                assertTrue(parameters.contains(InternalRepairLossPort.class));
                assertTrue(parameters.contains(FactoryRepairLossPort.class));
            } else {
                assertTrue(parameters.contains(RepairScrapPort.class), consumer.getName());
            }
        }
    }

    @Test
    void eachRepairHandoffRequiresTheCallersTransaction() throws ReflectiveOperationException {
        assertMandatory(InternalRepairLossPort.class, RepairService.class);
        assertMandatory(FactoryRepairLossPort.class, RepairFactoryService.class);
        assertMandatory(RepairScrapPort.class, RepairService.class);
    }

    private static void assertMandatory(Class<?> contract, Class<?> implementation) throws ReflectiveOperationException {
        assertTrue(contract.isAssignableFrom(implementation));
        for (var operation : contract.getMethods()) {
            var method = implementation.getMethod(operation.getName(), operation.getParameterTypes());
            var transaction = method.getAnnotation(Transactional.class);
            assertNotNull(transaction, method.getName());
            assertEquals(Propagation.MANDATORY, transaction.propagation(), method.getName());
        }
    }
}

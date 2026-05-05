package com.navigationapp

import android.graphics.RectF
import com.navigationapp.domain.model.*
import com.navigationapp.domain.usecases.ProcessDetectionsUseCase
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * NavigationEngineTest
 * ─────────────────────
 * Unit tests for the core navigation domain logic.
 * No Android framework dependencies — runs on JVM.
 *
 * Run with: ./gradlew test
 */
class ProcessDetectionsUseCaseTest {

    private lateinit var useCase: ProcessDetectionsUseCase

    @Before
    fun setup() {
        useCase = ProcessDetectionsUseCase()
    }

    // ── Empty detections ─────────────────────────────────────

    @Test
    fun `empty detections returns forward instruction`() {
        val result = useCase.execute(emptyList())
        assertEquals(Direction.FORWARD, result.direction)
        assertNull(result.obstacleWarning)
        assertEquals(Urgency.LOW, result.urgency)
    }

    // ── Critical distance ─────────────────────────────────────

    @Test
    fun `person at 0_8m returns critical stop`() {
        val detections = listOf(
            DetectedObject(
                id = 0, label = "person", confidence = 0.92f,
                boundingBox = RectF(0.3f, 0.2f, 0.7f, 0.8f),
                distance = 0.8f
            )
        )
        val result = useCase.execute(detections)
        assertEquals(Direction.STOP, result.direction)
        assertEquals(Urgency.CRITICAL, result.urgency)
        assertNotNull(result.obstacleWarning)
    }

    // ── Stairs detection ──────────────────────────────────────

    @Test
    fun `stairs detected returns high urgency caution`() {
        val detections = listOf(
            DetectedObject(
                id = 0, label = "stairs", confidence = 0.85f,
                boundingBox = RectF(0.2f, 0.5f, 0.8f, 0.9f),
                distance = 3.0f
            )
        )
        val result = useCase.execute(detections)
        assertEquals(Urgency.HIGH, result.urgency)
        assertNotNull(result.obstacleWarning)
        assertTrue(result.instruction.contains("Caution", ignoreCase = true))
    }

    // ── Side avoidance ────────────────────────────────────────

    @Test
    fun `obstacle on left triggers right turn`() {
        val detections = listOf(
            DetectedObject(
                id = 0, label = "chair", confidence = 0.78f,
                boundingBox = RectF(0.05f, 0.3f, 0.30f, 0.7f),  // left side box
                distance = 1.2f
            )
        )
        val result = useCase.execute(detections)
        assertEquals(Direction.RIGHT, result.direction)
    }

    @Test
    fun `obstacle on right triggers left turn`() {
        val detections = listOf(
            DetectedObject(
                id = 0, label = "chair", confidence = 0.78f,
                boundingBox = RectF(0.70f, 0.3f, 0.95f, 0.7f),  // right side box
                distance = 1.2f
            )
        )
        val result = useCase.execute(detections)
        assertEquals(Direction.LEFT, result.direction)
    }

    // ── Door detection ────────────────────────────────────────

    @Test
    fun `door detected returns forward with no warning`() {
        val detections = listOf(
            DetectedObject(
                id = 0, label = "door", confidence = 0.88f,
                boundingBox = RectF(0.3f, 0.1f, 0.7f, 0.9f),
                distance = 4.0f
            )
        )
        val result = useCase.execute(detections)
        assertEquals(Direction.FORWARD, result.direction)
        assertNull(result.obstacleWarning)
        assertTrue(result.instruction.contains("door", ignoreCase = true))
    }

    // ── Clear path ────────────────────────────────────────────

    @Test
    fun `far objects return clear path forward`() {
        val detections = listOf(
            DetectedObject(
                id = 0, label = "person", confidence = 0.65f,
                boundingBox = RectF(0.4f, 0.4f, 0.6f, 0.6f),
                distance = 8.0f   // far away
            )
        )
        val result = useCase.execute(detections)
        assertEquals(Direction.FORWARD, result.direction)
        assertNull(result.obstacleWarning)
    }
}

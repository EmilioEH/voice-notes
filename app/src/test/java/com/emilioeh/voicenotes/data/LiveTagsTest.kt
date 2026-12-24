package com.emilioeh.voicenotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTagsTest {
    @Test fun tagsToDosAndDecisions() {
        assertEquals(LiveTags.Tag.TODO, LiveTags.tag("I'll send the slides tomorrow."))
        assertEquals(LiveTags.Tag.TODO, LiveTags.tag("Can you book the room for Friday?"))
        assertEquals(LiveTags.Tag.TODO, LiveTags.tag("Don’t forget to call the vet."))
        assertEquals(LiveTags.Tag.DECISION, LiveTags.tag("Okay, let's go with the Austin venue."))
        assertEquals(LiveTags.Tag.DECISION, LiveTags.tag("We decided to ship on Monday, I'll tell the team."))
        assertEquals(null, LiveTags.tag("It was raining all morning."))
        assertEquals(null, LiveTags.tag("I'll be right back."))
        assertEquals(null, LiveTags.tag("This doesn't make sense here, and I'll show you."))
        assertEquals(null, LiveTags.tag("And I'd also say that it's not smooth."))
    }

    @Test fun aRequestIsNotSomeonesOwnPlan() {
        assertTrue(LiveTags.soundsLikePlan("Sure, I'll send them by Friday."))
        assertFalse(LiveTags.soundsLikePlan("Can you send me the tour dates?"))
        assertFalse(LiveTags.soundsLikePlan("Let's go with the Austin venue then."))
    }
}
